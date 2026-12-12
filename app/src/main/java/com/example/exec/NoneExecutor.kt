package com.example.exec

import com.example.data.prefs.SuspendCommandMethod

class NoneExecutor(
    private val reason: String = "No hay Root ni Shizuku activo. Activa uno en Ajustes para suspender apps."
) : CommandExecutor {

    override val id: String = "none"
    override val displayName: String = "Ninguno"

    override suspend fun isAvailable(): Boolean = false

    override suspend fun suspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult = CommandResult.Failure(reason, missingPrivilege = true)

    override suspend fun unsuspendApp(
        packageName: String,
        method: SuspendCommandMethod
    ): CommandResult = CommandResult.Failure(reason, missingPrivilege = true)
}
