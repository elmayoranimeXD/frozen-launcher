package com.example.ui.common

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.FrostLauncherApp
import com.example.R
import com.example.crash.CrashReporter
import com.example.crash.PreviousErrorNotice
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

object CrashReportUiHelper {

    private fun resolveTheme(context: Context, explicit: ResolvedFrostTheme?): ResolvedFrostTheme {
        return explicit
            ?: (context.applicationContext as? FrostLauncherApp)?.themeManager?.resolvedTheme?.value
            ?: ResolvedFrostTheme()
    }

    fun showPreviousErrorNoticeDialog(
        context: Context,
        notice: PreviousErrorNotice,
        theme: ResolvedFrostTheme? = null
    ) {
        val activeTheme = resolveTheme(context, theme)
        MaterialAlertDialogBuilder(context)
            .setTitle(notice.title)
            .setMessage(
                "Se guardó un reporte local del fallo anterior:\n\n${notice.summary}\n\nArchivo: ${notice.reportFile.name}"
            )
            .setPositiveButton("Ver") { _, _ ->
                showReportContentDialog(context, notice.reportFile, activeTheme)
            }
            .setNegativeButton("Compartir") { _, _ ->
                shareReport(context, notice.reportFile)
            }
            .setNeutralButton(R.string.close, null)
            .showFrostThemed(activeTheme)
    }

    fun showReportContentDialog(
        context: Context,
        file: File,
        theme: ResolvedFrostTheme? = null
    ) {
        val activeTheme = resolveTheme(context, theme)
        val text = CrashReporter.readReportText(file)
        val tv = TextView(context).apply {
            this.text = text
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(activeTheme.textColor)
            setTextIsSelectable(true)
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(context).apply {
            addView(tv)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(file.name)
            .setView(scroll)
            .setPositiveButton("Compartir") { _, _ ->
                shareReport(context, file)
            }
            .setNegativeButton(R.string.close, null)
            .showFrostThemed(activeTheme)
    }

    fun shareReport(context: Context, file: File) {
        if (!file.exists()) {
            Toast.makeText(context, "El archivo ya no existe.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            CrashReporter.recordAction("Compartir reporte: ${file.name}")
            val sendIntent = CrashReporter.buildShareIntent(context, file)
            context.startActivity(Intent.createChooser(sendIntent, "Compartir reporte de error"))
        } catch (t: Throwable) {
            Toast.makeText(
                context,
                "No se pudo compartir el reporte: ${t.message}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            else -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        }
    }

    fun formatDate(millis: Long): String {
        return java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date(millis))
    }
}
