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

enum class UnlockTimeoutOption(val key: String, val durationMs: Long, val labelEs: String) {
    THIRTY_SECONDS("30s", 30_000L, "30 s"),
    TWO_MINUTES("2m", 120_000L, "2 min"),
    UNTIL_SCREEN_OFF("screen_off", -1L, "Hasta apagar pantalla");

    companion object {
        fun fromKey(key: String?): UnlockTimeoutOption =
            entries.firstOrNull { it.key == key } ?: THIRTY_SECONDS
    }
}

enum class PrivateSpaceGesture(val key: String, val labelEs: String) {
    DOUBLE_TAP_HEADER("double_tap_header", "Doble toque cabecera"),
    LONG_PRESS_SEARCH("long_press_search", "Mantener búsqueda"),
    DISABLED("disabled", "Desactivado");

    companion object {
        fun fromKey(key: String?): PrivateSpaceGesture =
            entries.firstOrNull { it.key == key } ?: DOUBLE_TAP_HEADER
    }
}

enum class ControlPanelGesture(val key: String, val labelEs: String) {
    SWIPE_DOWN_EMPTY("swipe_down_empty", "Deslizar abajo en espacio vacío"),
    DOUBLE_TAP_EMPTY("double_tap_empty", "Doble toque en espacio vacío"),
    DISABLED("disabled", "Desactivado");

    companion object {
        fun fromKey(key: String?): ControlPanelGesture =
            entries.firstOrNull { it.key == key } ?: SWIPE_DOWN_EMPTY
    }
}

enum class LabelHideScope {
    DESKTOP,
    DRAWER,
    FOLDERS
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
    val wallpaperScrimIntensity: Float = DEFAULT_WALLPAPER_SCRIM_INTENSITY,
    val dailyFreedRamDate: String = "",
    val dailyFreedRamKb: Long = 0L,
    val smartDesktopEnabled: Boolean = true,
    val unlockTimeoutOption: UnlockTimeoutOption = UnlockTimeoutOption.THIRTY_SECONDS,
    val privateSpaceGesture: PrivateSpaceGesture = PrivateSpaceGesture.DOUBLE_TAP_HEADER,
    val controlPanelGesture: ControlPanelGesture = ControlPanelGesture.SWIPE_DOWN_EMPTY,
    val hideAppLabelsEnabled: Boolean = false,
    val hideLabelsDesktop: Boolean = true,
    val hideLabelsDrawer: Boolean = true,
    val hideLabelsFolders: Boolean = true,
    val quickPrivacyMode: Boolean = false
) {
    fun shouldHideLabels(scope: LabelHideScope): Boolean {
        if (quickPrivacyMode) return true
        if (!hideAppLabelsEnabled) return false
        return when (scope) {
            LabelHideScope.DESKTOP -> hideLabelsDesktop
            LabelHideScope.DRAWER -> hideLabelsDrawer
            LabelHideScope.FOLDERS -> hideLabelsFolders
        }
    }

    companion object {
        const val DEFAULT_WALLPAPER_SCRIM_INTENSITY = 0.25f
    }
}
