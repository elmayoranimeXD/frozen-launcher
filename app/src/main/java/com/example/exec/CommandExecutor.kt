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

    companion object {
        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

        fun isValidPackageName(packageName: String): Boolean =
            PACKAGE_REGEX.matches(packageName)
    }
}
