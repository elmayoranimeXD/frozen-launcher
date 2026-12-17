package com.example.monitor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.example.crash.CrashReporter
import com.example.data.db.LauncherRepository
import com.example.exec.CommandExecutorManager
import com.example.exec.CommandResult
import com.example.suspend.SafetyBlocklist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BootReceiverEntry(
    val packageName: String,
    val appLabel: String,
    val receiverClass: String,
    val shortReceiverName: String,
    val componentFlattened: String,
    val isEnabled: Boolean,
    val isSystemApp: Boolean
)

data class RestoreBootReceiversResult(
    val attempted: Int,
    val succeeded: Int,
    val errorMessage: String? = null
)

/**
 * Descubre receptores `BOOT_COMPLETED`, excluyendo estrictamente paquetes críticos protegidos
 * por [SafetyBlocklist], y permite desactivarlos o restaurarlos con Root o Shizuku.
 */
class BootReceiverManager(
    private val context: Context,
    private val repository: LauncherRepository,
    private val executorManager: CommandExecutorManager,
    private val safetyBlocklist: SafetyBlocklist
) {

    @Suppress("DEPRECATION")
    suspend fun queryBootReceivers(): List<BootReceiverEntry> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val protectedPackages = safetyBlocklist.getDynamicBlocklist().keys
        val intent = Intent(Intent.ACTION_BOOT_COMPLETED)
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.GET_RECEIVERS
        val resolves: List<ResolveInfo> = try {
            pm.queryBroadcastReceivers(intent, flags)
        } catch (_: Throwable) {
            emptyList()
        }

        val entriesByComponent = LinkedHashMap<String, BootReceiverEntry>()
        val labelCache = HashMap<String, String>()

        for (ri in resolves) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (protectedPackages.contains(pkg)) continue

            val rawCls = ai.name?.takeIf { it.isNotBlank() } ?: continue
            val fullCls = if (rawCls.startsWith(".")) "$pkg$rawCls" else rawCls
            val component = ComponentName(pkg, fullCls)
            val flattened = "$pkg/$fullCls"
            if (entriesByComponent.containsKey(flattened)) continue

            val appInfo = ai.applicationInfo
            val isSys = appInfo != null &&
                (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

            val appLabel = labelCache.getOrPut(pkg) {
                try {
                    if (appInfo != null) {
                        pm.getApplicationLabel(appInfo).toString().ifBlank { pkg }
                    } else {
                        pkg
                    }
                } catch (_: Throwable) {
                    pkg
                }
            }

            val isEnabled = isComponentCurrentlyEnabled(pm, component, ai.enabled)
            val shortName = fullCls.substringAfterLast('.')

            entriesByComponent[flattened] = BootReceiverEntry(
                packageName = pkg,
                appLabel = appLabel,
                receiverClass = fullCls,
                shortReceiverName = shortName,
                componentFlattened = flattened,
                isEnabled = isEnabled,
                isSystemApp = isSys
            )
        }

        // Incluir receptores previamente desactivados guardados en Room si el sistema no los devolvió en la consulta
        val savedDisabled = repository.getDisabledBootReceiversOnce()
        for (saved in savedDisabled) {
            if (protectedPackages.contains(saved.packageName)) continue
            if (entriesByComponent.containsKey(saved.componentFlattened)) continue
            val isInstalled = try {
                pm.getApplicationInfo(saved.packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
                true
            } catch (_: Throwable) {
                false
            }
            if (!isInstalled) {
                repository.removeDisabledBootReceiver(saved.componentFlattened)
                continue
            }
            val component = ComponentName(saved.packageName, saved.receiverClass)
            val isEnabled = isComponentCurrentlyEnabled(pm, component, defaultManifestEnabled = true)
            if (isEnabled) {
                repository.removeDisabledBootReceiver(saved.componentFlattened)
                continue
            }
            entriesByComponent[saved.componentFlattened] = BootReceiverEntry(
                packageName = saved.packageName,
                appLabel = saved.appLabel,
                receiverClass = saved.receiverClass,
                shortReceiverName = saved.receiverClass.substringAfterLast('.'),
                componentFlattened = saved.componentFlattened,
                isEnabled = false,
                isSystemApp = false
            )
        }

        entriesByComponent.values.sortedWith(
            compareBy<BootReceiverEntry> { it.isEnabled }
                .thenBy { it.isSystemApp }
                .thenBy { it.appLabel.lowercase() }
                .thenBy { it.shortReceiverName.lowercase() }
        )
    }

    suspend fun setReceiverEnabled(
        entry: BootReceiverEntry,
        enabled: Boolean
    ): CommandResult {
        if (safetyBlocklist.isProtected(entry.packageName)) {
            val reason = safetyBlocklist.getReason(entry.packageName) ?: "Protegida"
            return CommandResult.Failure("Bloqueada por seguridad ($reason): ${entry.packageName}")
        }
        val executor = executorManager.resolveExecutor()
        val result = executor.setComponentEnabled(entry.packageName, entry.receiverClass, enabled)
        if (result is CommandResult.Success) {
            CrashReporter.recordAction(
                if (enabled) "Activar inicio automático: ${entry.componentFlattened}"
                else "Desactivar inicio automático: ${entry.componentFlattened}"
            )
            if (enabled) {
                repository.removeDisabledBootReceiver(entry.componentFlattened)
            } else {
                repository.saveDisabledBootReceiver(
                    componentFlattened = entry.componentFlattened,
                    packageName = entry.packageName,
                    receiverClass = entry.receiverClass,
                    appLabel = entry.appLabel
                )
            }
        }
        return result
    }

    suspend fun restoreAllBootReceivers(): RestoreBootReceiversResult {
        val protectedPackages = safetyBlocklist.getDynamicBlocklist().keys
        val executor = executorManager.resolveExecutor()
        val savedDisabled = repository.getDisabledBootReceiversOnce()
        val discoveredDisabled = queryBootReceivers().filter { !it.isEnabled }

        val targets = LinkedHashMap<String, Pair<String, String>>()
        for (item in savedDisabled) {
            if (!protectedPackages.contains(item.packageName)) {
                targets[item.componentFlattened] = item.packageName to item.receiverClass
            }
        }
        for (item in discoveredDisabled) {
            if (!protectedPackages.contains(item.packageName)) {
                targets[item.componentFlattened] = item.packageName to item.receiverClass
            }
        }

        if (targets.isEmpty()) {
            return RestoreBootReceiversResult(attempted = 0, succeeded = 0)
        }
        if (!executor.isAvailable()) {
            val first = targets.values.first()
            val probe = executor.setComponentEnabled(first.first, first.second, true)
            val err = (probe as? CommandResult.Failure)?.reason
                ?: "No hay Root ni Shizuku activo para restaurar receptores."
            return RestoreBootReceiversResult(attempted = targets.size, succeeded = 0, errorMessage = err)
        }

        var okCount = 0
        var lastError: String? = null
        for ((flattened, pair) in targets) {
            when (val res = executor.setComponentEnabled(pair.first, pair.second, enabled = true)) {
                is CommandResult.Success -> {
                    okCount++
                    repository.removeDisabledBootReceiver(flattened)
                }
                is CommandResult.Failure -> {
                    lastError = res.reason
                }
            }
        }
        if (okCount > 0) {
            CrashReporter.recordAction("Restaurar inicio automático ($okCount/${targets.size})")
        }
        return RestoreBootReceiversResult(
            attempted = targets.size,
            succeeded = okCount,
            errorMessage = lastError
        )
    }

    companion object {
        fun buildSetReceiverEnabledCommand(
            packageName: String,
            receiverClass: String,
            enabled: Boolean
        ): String {
            val fullCls = if (receiverClass.startsWith(".")) "$packageName$receiverClass" else receiverClass
            val cmd = if (enabled) "enable" else "disable"
            return "pm $cmd $packageName/$fullCls"
        }

        fun isComponentCurrentlyEnabled(
            pm: PackageManager,
            component: ComponentName,
            defaultManifestEnabled: Boolean
        ): Boolean {
            return when (pm.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                else -> defaultManifestEnabled
            }
        }
    }
}
