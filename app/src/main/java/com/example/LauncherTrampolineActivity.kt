package com.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Trampolín invisible para CATEGORY_LAUNCHER.
 * Redirige siempre a la única instancia de MainActivity (CATEGORY_HOME, singleTask)
 * sin crear una segunda task estándar ni dejar actividades vivas en memoria.
 */
class LauncherTrampolineActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            setClass(this@LauncherTrampolineActivity, MainActivity::class.java)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            startActivity(homeIntent)
        } catch (_: Throwable) {
            val fallback = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(fallback)
        }
        finish()
    }
}
