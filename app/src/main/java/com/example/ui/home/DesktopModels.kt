package com.example.ui.home

import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FolderEntity
import org.json.JSONArray
import org.json.JSONObject

enum class DesktopWidgetType(
    val key: String,
    val titleEs: String,
    val subtitleEs: String,
    val defaultSpanX: Int,
    val defaultSpanY: Int,
    val minSpanX: Int,
    val minSpanY: Int,
    val maxSpanX: Int,
    val maxSpanY: Int
) {
    CLOCK(
        key = "clock",
        titleEs = "Reloj",
        subtitleEs = "Hora grande, fecha y frase editable (4×2)",
        defaultSpanX = 4,
        defaultSpanY = 2,
        minSpanX = 2,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 4
    ),
    NOTES(
        key = "notes",
        titleEs = "Notas (Markdown)",
        subtitleEs = "Notas locales con títulos, listas y código (2×2 o 4×2)",
        defaultSpanX = 2,
        defaultSpanY = 2,
        minSpanX = 2,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 6
    ),
    PERFORMANCE(
        key = "performance",
        titleEs = "Rendimiento",
        subtitleEs = "Batería en mA, RAM libre y RAM liberada hoy (2×2)",
        defaultSpanX = 2,
        defaultSpanY = 2,
        minSpanX = 2,
        minSpanY = 2,
        maxSpanX = 6,
        maxSpanY = 4
    ),
    APP_BAR(
        key = "app_bar",
        titleEs = "Barra de apps",
        subtitleEs = "Accesos rápidos con cristal líquido azul (4×1)",
        defaultSpanX = 4,
        defaultSpanY = 1,
        minSpanX = 2,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 2
    ),
    RECENT_APPS(
        key = "recent_apps",
        titleEs = "Recientes",
        subtitleEs = "Últimas apps abiertas sin duplicados (4×1 o 4×2)",
        defaultSpanX = 4,
        defaultSpanY = 1,
        minSpanX = 3,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 2
    ),
    MOST_USED_APPS(
        key = "most_used_apps",
        titleEs = "Más usadas",
        subtitleEs = "Apps más abiertas en 7 o 30 días (4×1 o 4×2)",
        defaultSpanX = 4,
        defaultSpanY = 1,
        minSpanX = 3,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 2
    ),
    SUGGESTED_APPS(
        key = "suggested_apps",
        titleEs = "Sugeridas ahora",
        subtitleEs = "Apps según tu franja horaria y día (4×1 o 4×2)",
        defaultSpanX = 4,
        defaultSpanY = 1,
        minSpanX = 3,
        minSpanY = 1,
        maxSpanX = 6,
        maxSpanY = 2
    ),
    PRIVATE_SPACE(
        key = "private_space",
        titleEs = "Espacio privado",
        subtitleEs = "Cajón o acceso directo protegido al Espacio privado (1×1 a 4×2)",
        defaultSpanX = 2,
        defaultSpanY = 1,
        minSpanX = 1,
        minSpanY = 1,
        maxSpanX = 4,
        maxSpanY = 2
    ),
    CONTROL_PANEL(
        key = "control_panel",
        titleEs = "Panel de control",
        subtitleEs = "Wi-Fi, Bluetooth, datos, brillo, volumen, linterna y música (4×2)",
        defaultSpanX = 4,
        defaultSpanY = 2,
        minSpanX = 3,
        minSpanY = 2,
        maxSpanX = 6,
        maxSpanY = 4
    );

    val isSmartWidget: Boolean
        get() = this == RECENT_APPS || this == MOST_USED_APPS || this == SUGGESTED_APPS

    fun clampSpan(rawX: Int, rawY: Int, gridCols: Int, gridRows: Int): Pair<Int, Int> {
        val effMaxX = minOf(maxSpanX, gridCols).coerceAtLeast(1)
        val effMinX = minOf(minSpanX, effMaxX).coerceAtLeast(1)
        val effMaxY = minOf(maxSpanY, gridRows).coerceAtLeast(1)
        val effMinY = minOf(minSpanY, effMaxY).coerceAtLeast(1)
        return rawX.coerceIn(effMinX, effMaxX) to rawY.coerceIn(effMinY, effMaxY)
    }

    companion object {
        fun fromKey(key: String?): DesktopWidgetType =
            entries.firstOrNull { it.key == key } ?: CLOCK
    }
}

data class DesktopWidgetConfig(
    val clockPhrase: String = DEFAULT_CLOCK_PHRASE,
    val notesMarkdown: String = DEFAULT_NOTES_MARKDOWN,
    val appBarPackages: List<String> = emptyList(),
    val smartAppCount: Int = DEFAULT_SMART_APP_COUNT,
    val mostUsedPeriodDays: Int = DEFAULT_MOST_USED_PERIOD_DAYS,
    val privateSpaceLabel: String = "",
    val privateSpaceShowCount: Boolean = true,
    val controlShowMediaCard: Boolean = true
) {
    companion object {
        const val DEFAULT_CLOCK_PHRASE = "Enfoque y calma"
        const val DEFAULT_NOTES_MARKDOWN =
            "# Notas\n- Toca para editar con **Markdown**\n> Todo guardado en local con `Frost`"
        const val MAX_APP_BAR_APPS = 8
        const val MIN_SMART_APP_COUNT = 4
        const val MAX_SMART_APP_COUNT = 8
        const val DEFAULT_SMART_APP_COUNT = 4
        const val DEFAULT_MOST_USED_PERIOD_DAYS = 7
        const val MOST_USED_PERIOD_30_DAYS = 30
        const val MAX_PRIVATE_LABEL_CHARS = 32
        private const val MAX_PHRASE_CHARS = 160
        private const val MAX_NOTES_CHARS = 32_768

        fun parse(widgetType: DesktopWidgetType, rawJson: String?): DesktopWidgetConfig {
            if (rawJson.isNullOrBlank()) return defaultsFor(widgetType)
            return try {
                val obj = JSONObject(rawJson)
                val phrase = if (obj.has("phrase") && !obj.isNull("phrase")) {
                    obj.optString("phrase", DEFAULT_CLOCK_PHRASE).take(MAX_PHRASE_CHARS)
                } else {
                    DEFAULT_CLOCK_PHRASE
                }
                val markdown = if (obj.has("markdown") && !obj.isNull("markdown")) {
                    obj.optString("markdown", DEFAULT_NOTES_MARKDOWN).take(MAX_NOTES_CHARS)
                } else {
                    DEFAULT_NOTES_MARKDOWN
                }
                val packagesArr = obj.optJSONArray("packages")
                val packages = if (packagesArr != null) {
                    val list = ArrayList<String>(minOf(packagesArr.length(), MAX_APP_BAR_APPS))
                    val seen = HashSet<String>()
                    for (i in 0 until packagesArr.length()) {
                        val pkg = packagesArr.optString(i, "").trim()
                        if (pkg.isNotEmpty() && seen.add(pkg)) {
                            list.add(pkg)
                            if (list.size >= MAX_APP_BAR_APPS) break
                        }
                    }
                    list
                } else {
                    emptyList()
                }
                val smartCount = obj.optInt("smartAppCount", DEFAULT_SMART_APP_COUNT)
                    .coerceIn(MIN_SMART_APP_COUNT, MAX_SMART_APP_COUNT)
                val rawPeriod = obj.optInt("periodDays", DEFAULT_MOST_USED_PERIOD_DAYS)
                val periodDays = if (rawPeriod >= MOST_USED_PERIOD_30_DAYS) {
                    MOST_USED_PERIOD_30_DAYS
                } else {
                    DEFAULT_MOST_USED_PERIOD_DAYS
                }
                val privateLabel = if (obj.has("privateLabel") && !obj.isNull("privateLabel")) {
                    obj.optString("privateLabel", "").trim().take(MAX_PRIVATE_LABEL_CHARS)
                } else {
                    ""
                }
                val privateShowCount = obj.optBoolean("showCount", true)
                val controlShowMedia = obj.optBoolean("showMediaCard", true)
                DesktopWidgetConfig(
                    clockPhrase = phrase,
                    notesMarkdown = markdown,
                    appBarPackages = packages,
                    smartAppCount = smartCount,
                    mostUsedPeriodDays = periodDays,
                    privateSpaceLabel = privateLabel,
                    privateSpaceShowCount = privateShowCount,
                    controlShowMediaCard = controlShowMedia
                )
            } catch (_: Throwable) {
                defaultsFor(widgetType)
            }
        }

        fun defaultsFor(widgetType: DesktopWidgetType): DesktopWidgetConfig = when (widgetType) {
            DesktopWidgetType.CLOCK -> DesktopWidgetConfig(clockPhrase = DEFAULT_CLOCK_PHRASE)
            DesktopWidgetType.NOTES -> DesktopWidgetConfig(notesMarkdown = DEFAULT_NOTES_MARKDOWN)
            DesktopWidgetType.PERFORMANCE -> DesktopWidgetConfig()
            DesktopWidgetType.APP_BAR -> DesktopWidgetConfig(appBarPackages = emptyList())
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetType.MOST_USED_APPS,
            DesktopWidgetType.SUGGESTED_APPS -> DesktopWidgetConfig(
                smartAppCount = DEFAULT_SMART_APP_COUNT,
                mostUsedPeriodDays = DEFAULT_MOST_USED_PERIOD_DAYS
            )
            DesktopWidgetType.PRIVATE_SPACE -> DesktopWidgetConfig(
                privateSpaceLabel = "",
                privateSpaceShowCount = true
            )
            DesktopWidgetType.CONTROL_PANEL -> DesktopWidgetConfig(
                controlShowMediaCard = true
            )
        }

        fun encodeClockPhrase(phrase: String): String {
            return JSONObject().put("phrase", phrase.trim().take(MAX_PHRASE_CHARS)).toString()
        }

        fun encodeNotesMarkdown(markdown: String): String {
            return JSONObject().put("markdown", markdown.take(MAX_NOTES_CHARS)).toString()
        }

        fun encodeAppBarPackages(packages: List<String>): String {
            val arr = JSONArray()
            val seen = HashSet<String>()
            for (pkg in packages) {
                val clean = pkg.trim()
                if (clean.isNotEmpty() && seen.add(clean)) {
                    arr.put(clean)
                    if (arr.length() >= MAX_APP_BAR_APPS) break
                }
            }
            return JSONObject().put("packages", arr).toString()
        }

        fun encodeSmartWidgetConfig(
            appCount: Int,
            periodDays: Int = DEFAULT_MOST_USED_PERIOD_DAYS
        ): String {
            val safeCount = appCount.coerceIn(MIN_SMART_APP_COUNT, MAX_SMART_APP_COUNT)
            val safePeriod = if (periodDays >= MOST_USED_PERIOD_30_DAYS) {
                MOST_USED_PERIOD_30_DAYS
            } else {
                DEFAULT_MOST_USED_PERIOD_DAYS
            }
            return JSONObject()
                .put("smartAppCount", safeCount)
                .put("periodDays", safePeriod)
                .toString()
        }

        fun encodePrivateSpaceConfig(
            label: String,
            showCount: Boolean = true
        ): String {
            return JSONObject()
                .put("privateLabel", label.trim().take(MAX_PRIVATE_LABEL_CHARS))
                .put("showCount", showCount)
                .toString()
        }

        fun encodeControlPanelConfig(showMediaCard: Boolean = true): String {
            return JSONObject()
                .put("showMediaCard", showMediaCard)
                .toString()
        }

        fun defaultJsonFor(widgetType: DesktopWidgetType): String = when (widgetType) {
            DesktopWidgetType.CLOCK -> encodeClockPhrase(DEFAULT_CLOCK_PHRASE)
            DesktopWidgetType.NOTES -> encodeNotesMarkdown(DEFAULT_NOTES_MARKDOWN)
            DesktopWidgetType.PERFORMANCE -> "{}"
            DesktopWidgetType.APP_BAR -> "{}"
            DesktopWidgetType.RECENT_APPS,
            DesktopWidgetType.MOST_USED_APPS,
            DesktopWidgetType.SUGGESTED_APPS -> encodeSmartWidgetConfig(
                appCount = DEFAULT_SMART_APP_COUNT,
                periodDays = DEFAULT_MOST_USED_PERIOD_DAYS
            )
            DesktopWidgetType.PRIVATE_SPACE -> encodePrivateSpaceConfig(
                label = "",
                showCount = true
            )
            DesktopWidgetType.CONTROL_PANEL -> encodeControlPanelConfig(
                showMediaCard = true
            )
        }
    }
}

sealed class DesktopTileModel {
    abstract val item: DesktopItemEntity
    val id: String get() = item.id
    val page: Int get() = item.page
    val column: Int get() = item.column
    val row: Int get() = item.row
    abstract val spanX: Int
    abstract val spanY: Int

    data class AppTile(
        override val item: DesktopItemEntity,
        val app: AppEntryEntity
    ) : DesktopTileModel() {
        override val spanX: Int get() = 1
        override val spanY: Int get() = 1
    }

    data class FolderTile(
        override val item: DesktopItemEntity,
        val folder: FolderEntity,
        val apps: List<AppEntryEntity>
    ) : DesktopTileModel() {
        override val spanX: Int get() = item.spanX.coerceIn(1, 2)
        override val spanY: Int get() = item.spanY.coerceIn(1, 2)
        val hasSuspendedApps: Boolean get() = apps.any { it.isSuspended }

        fun effectiveTitleScale(globalFolderTitleScale: Float): Float {
            return if (folder.titleScaleOverride > 0f) {
                folder.titleScaleOverride.coerceIn(0.75f, 1.50f)
            } else {
                globalFolderTitleScale.coerceIn(0.75f, 1.50f)
            }
        }
    }

    data class WidgetTile(
        override val item: DesktopItemEntity,
        val widgetType: DesktopWidgetType,
        val config: DesktopWidgetConfig
    ) : DesktopTileModel() {
        override val spanX: Int get() = item.spanX.coerceIn(1, 6)
        override val spanY: Int get() = item.spanY.coerceIn(1, 8)
    }
}

data class DesktopGridSnapshot(
    val columns: Int = 4,
    val rows: Int = 6,
    val pageCount: Int = 1,
    val pages: Map<Int, List<DesktopTileModel>> = emptyMap(),
    val allTiles: List<DesktopTileModel> = emptyList()
)
