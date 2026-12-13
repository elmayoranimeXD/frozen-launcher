package com.example.data.prefs

enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class ExecutorPreference(val key: String) {
    AUTO("auto"),
    ROOT("root"),
    SHIZUKU("shizuku"),
    NONE("none");

    companion object {
        fun fromKey(key: String?): ExecutorPreference =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

enum class SuspendCommandMethod(val key: String, val labelEs: String) {
    /** Congelar por defecto: pm disable-user --user 0 + am force-stop / pm enable */
    PM_DISABLE("pm_disable", "Congelar (pm disable-user)"),
    /** Modo más suave opcional: pm suspend / pm unsuspend */
    PM_SUSPEND("pm_suspend", "Suspender (pm suspend)");

    companion object {
        fun fromKey(key: String?): SuspendCommandMethod =
            entries.firstOrNull { it.key == key } ?: PM_DISABLE
    }
}

enum class DefaultSuspendTiming(val code: Int, val labelEs: String) {
    ON_CLOSE(0, "Al cerrar la app"),
    ONE_MINUTE(1, "A 1 minuto"),
    FIVE_MINUTES(2, "A 5 minutos"),
    CUSTOM(3, "Tiempo personalizado"),
    NEVER(4, "Nunca");

    companion object {
        fun fromCode(code: Int): DefaultSuspendTiming =
            entries.firstOrNull { it.code == code } ?: FIVE_MINUTES
    }
}

enum class ScreenOffSuspendTiming(val code: Int, val labelEs: String) {
    OFF(0, "Desactivado"),
    IMMEDIATE(1, "Inmediato"),
    ONE_MINUTE(2, "1 min"),
    FIVE_MINUTES(3, "5 min"),
    CUSTOM(4, "Personalizado");

    companion object {
        fun fromCode(code: Int): ScreenOffSuspendTiming =
            entries.firstOrNull { it.code == code } ?: OFF
    }
}

enum class PerformanceProfile(val key: String, val labelEs: String) {
    LIGHT("light", "Ligero"),
    BALANCED("balanced", "Equilibrado"),
    FULL("full", "Completo");

    companion object {
        fun fromKey(key: String?): PerformanceProfile =
            entries.firstOrNull { it.key == key } ?: BALANCED
    }
}

data class FrostPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val blurEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val executorPreference: ExecutorPreference = ExecutorPreference.AUTO,
    val suspendCommandMethod: SuspendCommandMethod = SuspendCommandMethod.PM_DISABLE,
    val defaultSuspendTiming: DefaultSuspendTiming = DefaultSuspendTiming.FIVE_MINUTES,
    val defaultCustomDelaySeconds: Int = 120,
    val screenOffSuspendTiming: ScreenOffSuspendTiming = ScreenOffSuspendTiming.OFF,
    val screenOffCustomDelaySeconds: Int = 60,
    val allowSystemAppsInSuspendList: Boolean = false,
    val activeThemeId: String = "frost_light_default",
    val desktopTextScale: Float = 1.0f,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val desktopColumns: Int = 4,
    val desktopRows: Int = 6,
    val desktopGridMigrated: Boolean = false,
    val defaultFolderSpanX: Int = 1,
    val defaultFolderSpanY: Int = 1,
    val folderTitleTextScale: Float = 1.0f,
    val allowWidgetOverlap: Boolean = false,
    val dailyFreedRamDate: String = "",
    val dailyFreedRamKb: Long = 0L
)
