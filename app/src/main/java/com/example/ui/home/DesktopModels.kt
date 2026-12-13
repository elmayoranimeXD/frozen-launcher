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
    );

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
    val appBarPackages: List<String> = emptyList()
) {
    companion object {
        const val DEFAULT_CLOCK_PHRASE = "Enfoque y calma"
        const val DEFAULT_NOTES_MARKDOWN =
            "# Notas\n- Toca para editar con **Markdown**\n> Todo guardado en local con `Frost`"
        const val MAX_APP_BAR_APPS = 8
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
                DesktopWidgetConfig(
                    clockPhrase = phrase,
                    notesMarkdown = markdown,
                    appBarPackages = packages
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

        fun defaultJsonFor(widgetType: DesktopWidgetType): String = when (widgetType) {
            DesktopWidgetType.CLOCK -> encodeClockPhrase(DEFAULT_CLOCK_PHRASE)
            DesktopWidgetType.NOTES -> encodeNotesMarkdown(DEFAULT_NOTES_MARKDOWN)
            DesktopWidgetType.PERFORMANCE -> "{}"
            DesktopWidgetType.APP_BAR -> "{}"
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
