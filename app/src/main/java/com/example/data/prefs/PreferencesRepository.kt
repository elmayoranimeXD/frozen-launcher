package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.frostDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "frost_launcher_settings"
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val BLUR_ENABLED = booleanPreferencesKey("blur_enabled")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val EXECUTOR_PREF = stringPreferencesKey("executor_preference")
        val SUSPEND_METHOD = stringPreferencesKey("suspend_command_method")
        val DEFAULT_TIMING = intPreferencesKey("default_suspend_timing")
        val DEFAULT_CUSTOM_SECONDS = intPreferencesKey("default_custom_delay_seconds")
        val SCREEN_OFF_TIMING = intPreferencesKey("screen_off_suspend_timing")
        val SCREEN_OFF_CUSTOM_SECONDS = intPreferencesKey("screen_off_custom_delay_seconds")
        val ALLOW_SYSTEM_APPS = booleanPreferencesKey("allow_system_apps_suspend")
        val ACTIVE_THEME_ID = stringPreferencesKey("active_theme_id")
        val DESKTOP_TEXT_SCALE = floatPreferencesKey("desktop_text_scale")
        val PERFORMANCE_PROFILE = stringPreferencesKey("performance_profile")
        val DESKTOP_COLUMNS = intPreferencesKey("desktop_columns")
        val DESKTOP_ROWS = intPreferencesKey("desktop_rows")
        val DESKTOP_GRID_MIGRATED = booleanPreferencesKey("desktop_grid_migrated")
        val DEFAULT_FOLDER_SPAN_X = intPreferencesKey("default_folder_span_x")
        val DEFAULT_FOLDER_SPAN_Y = intPreferencesKey("default_folder_span_y")
        val FOLDER_TITLE_TEXT_SCALE = floatPreferencesKey("folder_title_text_scale")
        val ALLOW_WIDGET_OVERLAP = booleanPreferencesKey("allow_widget_overlap")
        val WALLPAPER_SCRIM_INTENSITY = floatPreferencesKey("wallpaper_scrim_intensity")
        val DAILY_FREED_RAM_DATE = stringPreferencesKey("daily_freed_ram_date")
        val DAILY_FREED_RAM_KB = longPreferencesKey("daily_freed_ram_kb")
        val SMART_DESKTOP_ENABLED = booleanPreferencesKey("smart_desktop_enabled")
        val UNLOCK_TIMEOUT_OPTION = stringPreferencesKey("privacy_unlock_timeout")
        val PRIVATE_SPACE_GESTURE = stringPreferencesKey("privacy_drawer_gesture")
        val CONTROL_PANEL_GESTURE = stringPreferencesKey("control_panel_gesture")
        val HIDE_APP_LABELS_ENABLED = booleanPreferencesKey("privacy_hide_labels_enabled")
        val HIDE_LABELS_DESKTOP = booleanPreferencesKey("privacy_hide_labels_desktop")
        val HIDE_LABELS_DRAWER = booleanPreferencesKey("privacy_hide_labels_drawer")
        val HIDE_LABELS_FOLDERS = booleanPreferencesKey("privacy_hide_labels_folders")
        val QUICK_PRIVACY_MODE = booleanPreferencesKey("privacy_quick_mode")
    }

    val preferencesFlow: Flow<FrostPreferences> = context.frostDataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map(::mapPreferences)

    private fun mapPreferences(prefs: Preferences): FrostPreferences {
        val rawSpanX = (prefs[Keys.DEFAULT_FOLDER_SPAN_X] ?: 1).coerceIn(1, 2)
        val rawSpanY = (prefs[Keys.DEFAULT_FOLDER_SPAN_Y] ?: 1).coerceIn(1, 2)
        val safeSpanY = if (rawSpanX == 1 && rawSpanY > 1) 1 else rawSpanY
        return FrostPreferences(
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            blurEnabled = prefs[Keys.BLUR_ENABLED] ?: true,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            executorPreference = ExecutorPreference.fromKey(prefs[Keys.EXECUTOR_PREF]),
            suspendCommandMethod = SuspendCommandMethod.fromKey(prefs[Keys.SUSPEND_METHOD]),
            defaultSuspendTiming = DefaultSuspendTiming.fromCode(prefs[Keys.DEFAULT_TIMING] ?: 2),
            defaultCustomDelaySeconds = (prefs[Keys.DEFAULT_CUSTOM_SECONDS] ?: 120).coerceIn(5, 86400),
            screenOffSuspendTiming = ScreenOffSuspendTiming.fromCode(prefs[Keys.SCREEN_OFF_TIMING] ?: 0),
            screenOffCustomDelaySeconds = (prefs[Keys.SCREEN_OFF_CUSTOM_SECONDS] ?: 60).coerceIn(10, 3600),
            allowSystemAppsInSuspendList = prefs[Keys.ALLOW_SYSTEM_APPS] ?: false,
            activeThemeId = prefs[Keys.ACTIVE_THEME_ID]?.takeIf { it.isNotBlank() } ?: "frost_light_default",
            desktopTextScale = (prefs[Keys.DESKTOP_TEXT_SCALE] ?: 1.0f).coerceIn(0.75f, 1.50f),
            performanceProfile = PerformanceProfile.fromKey(prefs[Keys.PERFORMANCE_PROFILE]),
            desktopColumns = (prefs[Keys.DESKTOP_COLUMNS] ?: 4).coerceIn(3, 6),
            desktopRows = (prefs[Keys.DESKTOP_ROWS] ?: 6).coerceIn(4, 8),
            desktopGridMigrated = prefs[Keys.DESKTOP_GRID_MIGRATED] ?: false,
            defaultFolderSpanX = rawSpanX,
            defaultFolderSpanY = safeSpanY,
            folderTitleTextScale = (prefs[Keys.FOLDER_TITLE_TEXT_SCALE] ?: 1.0f).coerceIn(0.75f, 1.50f),
            allowWidgetOverlap = prefs[Keys.ALLOW_WIDGET_OVERLAP] ?: false,
            wallpaperScrimIntensity = (prefs[Keys.WALLPAPER_SCRIM_INTENSITY]
                ?: FrostPreferences.DEFAULT_WALLPAPER_SCRIM_INTENSITY).coerceIn(0f, 1f),
            dailyFreedRamDate = prefs[Keys.DAILY_FREED_RAM_DATE].orEmpty(),
            dailyFreedRamKb = (prefs[Keys.DAILY_FREED_RAM_KB] ?: 0L).coerceAtLeast(0L),
            smartDesktopEnabled = prefs[Keys.SMART_DESKTOP_ENABLED] ?: true,
            unlockTimeoutOption = UnlockTimeoutOption.fromKey(prefs[Keys.UNLOCK_TIMEOUT_OPTION]),
            privateSpaceGesture = PrivateSpaceGesture.fromKey(prefs[Keys.PRIVATE_SPACE_GESTURE]),
            controlPanelGesture = ControlPanelGesture.fromKey(prefs[Keys.CONTROL_PANEL_GESTURE]),
            hideAppLabelsEnabled = prefs[Keys.HIDE_APP_LABELS_ENABLED] ?: false,
            hideLabelsDesktop = prefs[Keys.HIDE_LABELS_DESKTOP] ?: true,
            hideLabelsDrawer = prefs[Keys.HIDE_LABELS_DRAWER] ?: true,
            hideLabelsFolders = prefs[Keys.HIDE_LABELS_FOLDERS] ?: true,
            quickPrivacyMode = prefs[Keys.QUICK_PRIVACY_MODE] ?: false
        )
    }

    suspend fun getSnapshot(): FrostPreferences = preferencesFlow.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.frostDataStore.edit { it[Keys.THEME_MODE] = mode.key }
    }

    suspend fun setBlurEnabled(enabled: Boolean) {
        context.frostDataStore.edit { it[Keys.BLUR_ENABLED] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.frostDataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    suspend fun setExecutorPreference(pref: ExecutorPreference) {
        context.frostDataStore.edit { it[Keys.EXECUTOR_PREF] = pref.key }
    }

    suspend fun setSuspendCommandMethod(method: SuspendCommandMethod) {
        context.frostDataStore.edit { it[Keys.SUSPEND_METHOD] = method.key }
    }

    suspend fun setDefaultSuspendTiming(timing: DefaultSuspendTiming) {
        context.frostDataStore.edit { it[Keys.DEFAULT_TIMING] = timing.code }
    }

    suspend fun setDefaultCustomDelaySeconds(seconds: Int) {
        context.frostDataStore.edit {
            it[Keys.DEFAULT_CUSTOM_SECONDS] = seconds.coerceIn(5, 86400)
        }
    }

    suspend fun setScreenOffSuspendTiming(timing: ScreenOffSuspendTiming) {
        context.frostDataStore.edit { it[Keys.SCREEN_OFF_TIMING] = timing.code }
    }

    suspend fun setScreenOffCustomDelaySeconds(seconds: Int) {
        context.frostDataStore.edit {
            it[Keys.SCREEN_OFF_CUSTOM_SECONDS] = seconds.coerceIn(10, 3600)
        }
    }

    suspend fun setAllowWidgetOverlap(allowed: Boolean) {
        context.frostDataStore.edit {
            it[Keys.ALLOW_WIDGET_OVERLAP] = allowed
        }
    }

    suspend fun setWallpaperScrimIntensity(intensity: Float) {
        context.frostDataStore.edit {
            it[Keys.WALLPAPER_SCRIM_INTENSITY] = intensity.coerceIn(0f, 1f)
        }
    }

    suspend fun setAllowSystemAppsInSuspendList(allowed: Boolean) {
        context.frostDataStore.edit { it[Keys.ALLOW_SYSTEM_APPS] = allowed }
    }

    suspend fun setActiveThemeId(themeId: String) {
        context.frostDataStore.edit {
            it[Keys.ACTIVE_THEME_ID] = themeId.ifBlank { "frost_light_default" }
        }
    }

    suspend fun applyThemePreferencesBatch(
        themeId: String,
        themeMode: ThemeMode,
        textScale: Float,
        performanceProfile: PerformanceProfile,
        blurEnabled: Boolean
    ): FrostPreferences {
        val updated = context.frostDataStore.edit {
            it[Keys.ACTIVE_THEME_ID] = themeId.ifBlank { "frost_light_default" }
            it[Keys.THEME_MODE] = themeMode.key
            it[Keys.DESKTOP_TEXT_SCALE] = textScale.coerceIn(0.75f, 1.50f)
            it[Keys.PERFORMANCE_PROFILE] = performanceProfile.key
            it[Keys.BLUR_ENABLED] = blurEnabled
        }
        return mapPreferences(updated)
    }

    suspend fun setDesktopTextScale(scale: Float) {
        context.frostDataStore.edit {
            it[Keys.DESKTOP_TEXT_SCALE] = scale.coerceIn(0.75f, 1.50f)
        }
    }

    suspend fun setPerformanceProfile(profile: PerformanceProfile) {
        context.frostDataStore.edit {
            it[Keys.PERFORMANCE_PROFILE] = profile.key
        }
    }

    suspend fun setDesktopColumns(columns: Int) {
        context.frostDataStore.edit {
            it[Keys.DESKTOP_COLUMNS] = columns.coerceIn(3, 6)
        }
    }

    suspend fun setDesktopRows(rows: Int) {
        context.frostDataStore.edit {
            it[Keys.DESKTOP_ROWS] = rows.coerceIn(4, 8)
        }
    }

    suspend fun setDesktopGridSize(columns: Int, rows: Int) {
        context.frostDataStore.edit {
            it[Keys.DESKTOP_COLUMNS] = columns.coerceIn(3, 6)
            it[Keys.DESKTOP_ROWS] = rows.coerceIn(4, 8)
        }
    }

    suspend fun setDesktopGridMigrated(migrated: Boolean) {
        context.frostDataStore.edit {
            it[Keys.DESKTOP_GRID_MIGRATED] = migrated
        }
    }

    suspend fun setDefaultFolderSpan(spanX: Int, spanY: Int) {
        val sx = spanX.coerceIn(1, 2)
        val sy = if (sx == 1) 1 else spanY.coerceIn(1, 2)
        context.frostDataStore.edit {
            it[Keys.DEFAULT_FOLDER_SPAN_X] = sx
            it[Keys.DEFAULT_FOLDER_SPAN_Y] = sy
        }
    }

    suspend fun setFolderTitleTextScale(scale: Float) {
        context.frostDataStore.edit {
            it[Keys.FOLDER_TITLE_TEXT_SCALE] = scale.coerceIn(0.75f, 1.50f)
        }
    }

    suspend fun addDailyFreedRamKb(deltaKb: Long, todayDateKey: String) {
        if (deltaKb <= 0L || todayDateKey.isBlank()) return
        context.frostDataStore.edit { prefs ->
            val prevDate = prefs[Keys.DAILY_FREED_RAM_DATE].orEmpty()
            val baseKb = if (prevDate == todayDateKey) {
                (prefs[Keys.DAILY_FREED_RAM_KB] ?: 0L).coerceAtLeast(0L)
            } else {
                0L
            }
            prefs[Keys.DAILY_FREED_RAM_DATE] = todayDateKey
            prefs[Keys.DAILY_FREED_RAM_KB] = (baseKb + deltaKb).coerceAtLeast(0L)
        }
    }

    suspend fun resetDailyFreedRamIfNewDay(todayDateKey: String) {
        if (todayDateKey.isBlank()) return
        context.frostDataStore.edit { prefs ->
            if (prefs[Keys.DAILY_FREED_RAM_DATE].orEmpty() != todayDateKey) {
                prefs[Keys.DAILY_FREED_RAM_DATE] = todayDateKey
                prefs[Keys.DAILY_FREED_RAM_KB] = 0L
            }
        }
    }

    suspend fun setSmartDesktopEnabled(enabled: Boolean) {
        context.frostDataStore.edit {
            it[Keys.SMART_DESKTOP_ENABLED] = enabled
        }
    }

    suspend fun setUnlockTimeoutOption(option: UnlockTimeoutOption) {
        context.frostDataStore.edit {
            it[Keys.UNLOCK_TIMEOUT_OPTION] = option.key
        }
    }

    suspend fun setPrivateSpaceGesture(gesture: PrivateSpaceGesture) {
        context.frostDataStore.edit {
            it[Keys.PRIVATE_SPACE_GESTURE] = gesture.key
        }
    }

    suspend fun setControlPanelGesture(gesture: ControlPanelGesture) {
        context.frostDataStore.edit {
            it[Keys.CONTROL_PANEL_GESTURE] = gesture.key
        }
    }

    suspend fun setHideAppLabelsEnabled(enabled: Boolean) {
        context.frostDataStore.edit {
            it[Keys.HIDE_APP_LABELS_ENABLED] = enabled
        }
    }

    suspend fun setHideLabelsScope(desktop: Boolean, drawer: Boolean, folders: Boolean) {
        context.frostDataStore.edit {
            it[Keys.HIDE_LABELS_DESKTOP] = desktop
            it[Keys.HIDE_LABELS_DRAWER] = drawer
            it[Keys.HIDE_LABELS_FOLDERS] = folders
        }
    }

    suspend fun setQuickPrivacyMode(active: Boolean) {
        context.frostDataStore.edit {
            it[Keys.QUICK_PRIVACY_MODE] = active
        }
    }
}
