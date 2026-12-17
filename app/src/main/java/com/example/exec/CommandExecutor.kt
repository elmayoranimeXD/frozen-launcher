package com.example.exec

import com.example.data.prefs.SuspendCommandMethod

sealed class CommandResult {
    data class Success(
        val output: String = "",
        val transport: String = ""
    ) : CommandResult()

    data class Failure(
        val reason: String,
        val missingPrivilege: Boolean = false
    ) : CommandResult()
}

interface CommandExecutor {
    val id: String
    val displayName: String

    suspend fun isAvailable(): Boolean

    suspend fun warmup() = Unit

    suspend fun suspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult

    suspend fun unsuspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult

    suspend fun readPackagePssKb(packageName: String): Long? = null

    suspend fun forceStopPackage(packageName: String): CommandResult =
        CommandResult.Failure("No hay Root ni Shizuku activo. Activa uno en Ajustes.", missingPrivilege = true)

    suspend fun readActiveUserProcessesPss(): CommandResult =
        CommandResult.Failure("No hay Root ni Shizuku activo. Activa uno en Ajustes.", missingPrivilege = true)

    suspend fun setComponentEnabled(
        packageName: String,
        receiverClass: String,
        enabled: Boolean
    ): CommandResult =
        CommandResult.Failure("No hay Root ni Shizuku activo. Activa uno en Ajustes.", missingPrivilege = true)

    suspend fun executeControlAction(
        action: String,
        argument: String
    ): CommandResult =
        CommandResult.Failure("No hay Root ni Shizuku activo. Activa uno en Ajustes.", missingPrivilege = true)

    companion object {
        const val INTERNAL_QUERY_TOKEN = "com.frost.query"
        const val ACTION_CONTROL_WIFI = "control_wifi"
        const val ACTION_CONTROL_DATA = "control_data"
        const val ACTION_CONTROL_BLUETOOTH = "control_bluetooth"
        const val ACTION_CONTROL_BRIGHTNESS = "control_brightness"

        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
        private val CLASS_REGEX = Regex("^\\.?[a-zA-Z_][a-zA-Z0-9_$.]*$")

        fun isValidPackageName(packageName: String): Boolean =
            PACKAGE_REGEX.matches(packageName)

        fun isValidComponentFlattened(component: String): Boolean {
            val slash = component.indexOf('/')
            if (slash <= 0 || slash >= component.length - 1) return false
            if (component.indexOf('/', slash + 1) >= 0) return false
            val pkg = component.substring(0, slash)
            val cls = component.substring(slash + 1)
            return isValidPackageName(pkg) && CLASS_REGEX.matches(cls)
        }

        fun isValidControlAction(action: String, argument: String): Boolean {
            return when (action) {
                ACTION_CONTROL_WIFI,
                ACTION_CONTROL_DATA,
                ACTION_CONTROL_BLUETOOTH -> argument == "enable" || argument == "disable"
                ACTION_CONTROL_BRIGHTNESS -> argument.toIntOrNull()?.let { it in 0..255 } == true
                else -> false
            }
        }
    }
}
