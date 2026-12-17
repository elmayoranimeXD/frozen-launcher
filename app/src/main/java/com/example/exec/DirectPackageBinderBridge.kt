package com.example.exec

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.PersistableBundle
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Puente directo a las interfaces Binder del sistema (IPackageManager e IActivityManager)
 * para habilitar/deshabilitar, suspender y detener apps sin crear procesos de shell `pm` / `am`.
 *
 * Funciona tanto con `ShizukuBinderWrapper(SystemServiceHelper.getSystemService(...))`
 * como dentro de `RootPackageService` (proceso root de libsu) vía `ServiceManager.getService(...)`.
 */
class DirectPackageBinderBridge(
    private val serviceBinderProvider: (String) -> IBinder?,
    private val callingPackageProvider: () -> String
) {

    @Volatile
    private var cachedPackageManager: Any? = null

    @Volatile
    private var cachedPackageBinder: IBinder? = null

    @Volatile
    private var cachedActivityManager: Any? = null

    @Volatile
    private var cachedActivityBinder: IBinder? = null

    @Volatile
    private var cachedSetEnabledMethod: Method? = null

    @Volatile
    private var cachedForceStopMethod: Method? = null

    @Volatile
    private var cachedSuspendMethod: Method? = null

    fun warmup(): Boolean {
        ensureHiddenApiExemptions()
        return getPackageManagerInterface() != null
    }

    fun resetCache() {
        cachedPackageManager = null
        cachedPackageBinder = null
        cachedActivityManager = null
        cachedActivityBinder = null
    }

    fun setApplicationEnabled(packageName: String, enabled: Boolean, userId: Int = 0): Result<Unit> {
        return try {
            ensureHiddenApiExemptions()
            val pm = getPackageManagerInterface()
                ?: return Result.failure(IllegalStateException("IPackageManager no disponible"))

            val method = cachedSetEnabledMethod ?: pm.javaClass.getMethod(
                "setApplicationEnabledSetting",
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java
            ).also { cachedSetEnabledMethod = it }

            val newState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
            }
            val callingPkg = callingPackageProvider()
            method.invoke(pm, packageName, newState, 0, userId, callingPkg)
            Result.success(Unit)
        } catch (t: Throwable) {
            val root = unwrapReflectionThrowable(t)
            if (root is android.os.DeadObjectException) {
                resetCache()
            }
            Result.failure(root)
        }
    }

    fun forceStopPackage(packageName: String, userId: Int = 0): Result<Unit> {
        return try {
            ensureHiddenApiExemptions()
            val am = getActivityManagerInterface()
                ?: return Result.failure(IllegalStateException("IActivityManager no disponible"))

            val method = cachedForceStopMethod ?: am.javaClass.getMethod(
                "forceStopPackage",
                String::class.java,
                Int::class.javaPrimitiveType
            ).also { cachedForceStopMethod = it }

            method.invoke(am, packageName, userId)
            Result.success(Unit)
        } catch (t: Throwable) {
            val root = unwrapReflectionThrowable(t)
            if (root is android.os.DeadObjectException) {
                cachedActivityManager = null
                cachedActivityBinder = null
            }
            Result.failure(root)
        }
    }

    fun setComponentEnabled(
        packageName: String,
        receiverClass: String,
        enabled: Boolean,
        userId: Int = 0
    ): Result<Unit> {
        return try {
            ensureHiddenApiExemptions()
            val pm = getPackageManagerInterface()
                ?: return Result.failure(IllegalStateException("IPackageManager no disponible"))

            val fullClass = if (receiverClass.startsWith(".")) "$packageName$receiverClass" else receiverClass
            val component = android.content.ComponentName(packageName, fullClass)
            val newState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            val flags = PackageManager.DONT_KILL_APP
            val callingPkg = callingPackageProvider()

            val fiveArg = try {
                pm.javaClass.getMethod(
                    "setComponentEnabledSetting",
                    android.content.ComponentName::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    String::class.java
                )
            } catch (_: NoSuchMethodException) {
                null
            }

            if (fiveArg != null) {
                fiveArg.invoke(pm, component, newState, flags, userId, callingPkg)
            } else {
                val fourArg = pm.javaClass.getMethod(
                    "setComponentEnabledSetting",
                    android.content.ComponentName::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                fourArg.invoke(pm, component, newState, flags, userId)
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            val root = unwrapReflectionThrowable(t)
            if (root is android.os.DeadObjectException) {
                resetCache()
            }
            Result.failure(root)
        }
    }

    fun setPackageSuspended(packageName: String, suspended: Boolean, userId: Int = 0): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return Result.failure(UnsupportedOperationException("API de suspensión requiere Android 9+"))
        }
        return try {
            ensureHiddenApiExemptions()
            val pm = getPackageManagerInterface()
                ?: return Result.failure(IllegalStateException("IPackageManager no disponible"))

            val method = cachedSuspendMethod ?: pm.javaClass.methods.firstOrNull { m ->
                m.name == "setPackagesSuspendedAsUser"
            }?.also { cachedSuspendMethod = it }
                ?: return Result.failure(NoSuchMethodException("setPackagesSuspendedAsUser no encontrado"))

            val callingPkg = callingPackageProvider()
            val args = buildSuspendArgs(
                paramTypes = method.parameterTypes,
                packageName = packageName,
                suspended = suspended,
                callingPackage = callingPkg,
                userId = userId
            ) ?: return Result.failure(
                UnsupportedOperationException("Firma no compatible de setPackagesSuspendedAsUser")
            )

            val failed = method.invoke(pm, *args) as? Array<*>
            if (failed != null && failed.isNotEmpty()) {
                Result.failure(IllegalStateException("El sistema rechazó suspender: ${failed.joinToString()}"))
            } else {
                Result.success(Unit)
            }
        } catch (t: Throwable) {
            val root = unwrapReflectionThrowable(t)
            if (root is android.os.DeadObjectException) {
                resetCache()
            }
            Result.failure(root)
        }
    }

    private fun buildSuspendArgs(
        paramTypes: Array<Class<*>>,
        packageName: String,
        suspended: Boolean,
        callingPackage: String,
        userId: Int
    ): Array<Any?>? {
        val lastStringIndex = paramTypes.indexOfLast { it == String::class.java }
        val args = arrayOfNulls<Any?>(paramTypes.size)
        for (i in paramTypes.indices) {
            val type = paramTypes[i]
            args[i] = when {
                type.isArray && type.componentType == String::class.java -> arrayOf(packageName)
                type == Boolean::class.javaPrimitiveType || type == Boolean::class.java -> suspended
                type == PersistableBundle::class.java -> null
                type.name.endsWith("SuspendDialogInfo") -> null
                type == String::class.java -> if (i == lastStringIndex) callingPackage else null
                type == Int::class.javaPrimitiveType || type == Int::class.java -> {
                    // Cualquier int previo al último String corresponde a flags (0); posteriores son userId
                    if (lastStringIndex >= 0 && i < lastStringIndex) 0 else userId
                }
                else -> return null
            }
        }
        return args
    }

    @SuppressLint("PrivateApi")
    private fun getPackageManagerInterface(): Any? {
        val existing = cachedPackageManager
        val existingBinder = cachedPackageBinder
        if (existing != null && existingBinder != null && existingBinder.isBinderAlive) {
            return existing
        }
        val binder = serviceBinderProvider("package") ?: return null
        val stubClass = Class.forName("android.content.pm.IPackageManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        val proxy = asInterface.invoke(null, binder) ?: return null
        cachedPackageBinder = (proxy as? IInterface)?.asBinder() ?: binder
        cachedPackageManager = proxy
        return proxy
    }

    @SuppressLint("PrivateApi")
    private fun getActivityManagerInterface(): Any? {
        val existing = cachedActivityManager
        val existingBinder = cachedActivityBinder
        if (existing != null && existingBinder != null && existingBinder.isBinderAlive) {
            return existing
        }
        val binder = serviceBinderProvider("activity") ?: return null
        val stubClass = Class.forName("android.app.IActivityManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        val proxy = asInterface.invoke(null, binder) ?: return null
        cachedActivityBinder = (proxy as? IInterface)?.asBinder() ?: binder
        cachedActivityManager = proxy
        return proxy
    }

    private fun unwrapReflectionThrowable(t: Throwable): Throwable {
        return if (t is InvocationTargetException && t.targetException != null) {
            t.targetException
        } else {
            t
        }
    }

    companion object {
        @Volatile
        private var hiddenApiInitialized = false

        fun ensureHiddenApiExemptions() {
            if (hiddenApiInitialized) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    HiddenApiBypass.addHiddenApiExemptions("")
                } catch (_: Throwable) {
                }
            }
            hiddenApiInitialized = true
        }
    }
}
