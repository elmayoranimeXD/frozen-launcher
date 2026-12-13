package com.example.theme

enum class ValidationSeverity {
    ERROR,
    WARNING
}

/**
 * Incidencia estructurada de validación de tema (error bloqueante o advertencia).
 * Pensada tanto para mostrarse al usuario como para copiarse y pegarse en una IA.
 */
data class ThemeValidationIssue(
    val severity: ValidationSeverity,
    val field: String,
    val receivedValue: String,
    val problem: String,
    val allowedRange: String,
    val relatedFile: String? = "theme.json"
) {
    fun formatBlock(): String = buildString {
        appendLine("Campo: $field")
        appendLine("Valor: $receivedValue")
        appendLine("Problema: $problem")
        append("Valor permitido: $allowedRange")
        if (!relatedFile.isNullOrBlank()) {
            appendLine()
            append("Archivo: $relatedFile")
        }
    }
}

data class ThemeValidationReport(
    val sourceName: String,
    val issues: List<ThemeValidationIssue>,
    val spec: FrostThemeSpec? = null
) {
    val blockingErrors: List<ThemeValidationIssue>
        get() = issues.filter { it.severity == ValidationSeverity.ERROR }

    val warnings: List<ThemeValidationIssue>
        get() = issues.filter { it.severity == ValidationSeverity.WARNING }

    val isValid: Boolean
        get() = blockingErrors.isEmpty() && spec != null

    fun summaryMessage(): String {
        val first = blockingErrors.firstOrNull()
        return if (first != null) {
            "${first.field}: ${first.problem}"
        } else {
            "Tema válido (${warnings.size} advertencias)."
        }
    }

    fun formatForUserAndAi(): String = buildString {
        appendLine("Informe de validación de tema — Frost Launcher")
        appendLine("Origen: $sourceName")
        appendLine("Estado: ${if (isValid) "Válido con advertencias" else "Inválido (${blockingErrors.size} errores)"}")

        if (blockingErrors.isNotEmpty()) {
            appendLine()
            appendLine("=== ERRORES BLOQUEANTES ===")
            blockingErrors.forEachIndexed { index, issue ->
                if (index > 0) appendLine()
                appendLine(issue.formatBlock())
            }
        }

        if (warnings.isNotEmpty()) {
            appendLine()
            appendLine("=== ADVERTENCIAS (no bloqueantes) ===")
            warnings.forEachIndexed { index, issue ->
                if (index > 0) appendLine()
                appendLine(issue.formatBlock())
            }
        }
    }.trim()
}

class ThemeValidationException(
    val report: ThemeValidationReport,
    cause: Throwable? = null
) : IllegalArgumentException(report.summaryMessage(), cause)
