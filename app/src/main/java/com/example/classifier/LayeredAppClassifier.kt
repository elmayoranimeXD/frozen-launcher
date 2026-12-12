package com.example.classifier

import android.content.Context
import android.content.pm.ApplicationInfo
import com.example.classifier.AppClassifier.AppMetadata
import com.example.classifier.AppClassifier.ClassificationResult
import com.example.classifier.AppClassifier.ClassificationSource
import com.example.classifier.AppClassifier.FolderAssignment
import com.example.classifier.AppClassifier.ReorganizePreview
import com.example.data.db.AppEntryEntity
import com.example.data.db.ClassifierOverrideEntity
import com.example.data.db.FolderEntity
import com.example.data.db.FrozenAppEntity
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

class LayeredAppClassifier(private val context: Context) : AppClassifier {

    companion object {
        const val FOLDER_OTHER_ID = "otros"
        const val FOLDER_OTHER_NAME = "Otros"
        const val MIN_APPS_FOR_AUTO_FOLDER = 3
    }

    private data class KnownDictionary(
        val folderNames: Map<String, String>,
        val packageToFolder: Map<String, String>
    )

    private val defaultFolderNames = mapOf(
        "social" to "Social",
        "media" to "Multimedia",
        "games" to "Juegos",
        "productivity" to "Productividad",
        "tools" to "Herramientas",
        "finance" to "Finanzas",
        "shopping" to "Compras",
        "travel" to "Mapas y Viajes",
        "news" to "Noticias y Lectura",
        "health" to "Salud",
        FOLDER_OTHER_ID to FOLDER_OTHER_NAME
    )

    private val folderSortOrder = mapOf(
        "social" to 10,
        "media" to 20,
        "games" to 30,
        "productivity" to 40,
        "tools" to 50,
        "finance" to 60,
        "shopping" to 70,
        "travel" to 80,
        "news" to 90,
        "health" to 100,
        FOLDER_OTHER_ID to 999
    )

    private val keywordRules: List<Pair<String, Set<String>>> = listOf(
        "games" to setOf(
            "game", "games", "juego", "juegos", "play", "arcade", "puzzle", "rompecabezas",
            "chess", "ajedrez", "racing", "carreras", "shooter", "rpg", "craft", "casino",
            "poker", "solitaire", "solitario", "sudoku", "trivia", "quest", "battle"
        ),
        "social" to setOf(
            "chat", "mensaj", "message", "messaging", "social", "talk", "call", "llamada",
            "phone", "telefono", "contact", "contacto", "forum", "foro", "community",
            "comunidad", "dating", "citas", "mail", "correo", "sms", "dialer", "marcador"
        ),
        "media" to setOf(
            "music", "musica", "video", "player", "reproductor", "audio", "podcast",
            "radio", "camera", "camara", "photo", "foto", "fotos", "gallery", "galeria",
            "stream", "streaming", "tv", "cinema", "cine", "movie", "pelicula", "sound",
            "sonido", "editor", "recorder", "grabadora"
        ),
        "finance" to setOf(
            "bank", "banco", "banca", "wallet", "cartera", "billetera", "pay", "pago",
            "pagos", "money", "dinero", "finance", "finanza", "finanzas", "crypto",
            "cripto", "invest", "inversion", "credito", "credit", "tarjeta", "card", "cash"
        ),
        "shopping" to setOf(
            "shop", "shopping", "store", "tienda", "compra", "compras", "market",
            "mercado", "buy", "delivery", "envio", "food", "comida", "pedido", "pedidos",
            "deal", "oferta", "ofertas", "cart", "carrito"
        ),
        "travel" to setOf(
            "map", "maps", "mapa", "mapas", "gps", "nav", "navigation", "navegacion",
            "travel", "viaje", "viajes", "flight", "vuelo", "vuelos", "hotel", "taxi",
            "ride", "bus", "metro", "train", "tren", "ruta", "route", "traffic", "trafico"
        ),
        "productivity" to setOf(
            "note", "notes", "nota", "notas", "doc", "docs", "document", "documento",
            "pdf", "office", "oficina", "calendar", "calendario", "task", "tasks",
            "tarea", "tareas", "todo", "agenda", "drive", "cloud", "nube", "scan",
            "escaner", "work", "trabajo", "meet", "reunion", "sheet", "hoja"
        ),
        "news" to setOf(
            "news", "noticia", "noticias", "read", "leer", "lectura", "book", "libro",
            "libros", "ebook", "manga", "comic", "article", "articulo", "wiki",
            "newspaper", "periodico", "diario", "revista", "magazine", "rss"
        ),
        "health" to setOf(
            "health", "salud", "fit", "fitness", "workout", "entrenamiento", "gym",
            "ejercicio", "run", "correr", "step", "pasos", "sleep", "sueno", "medit",
            "yoga", "diet", "dieta", "medic", "medicina", "doctor"
        ),
        "tools" to setOf(
            "tool", "tools", "herramienta", "herramientas", "util", "utility", "file",
            "files", "archivo", "archivos", "explorer", "browser", "navegador", "calc",
            "calculadora", "clock", "reloj", "alarm", "alarma", "weather", "clima",
            "tiempo", "clean", "limpiador", "vpn", "wifi", "root", "shell", "terminal",
            "settings", "ajustes", "config", "backup", "copia", "qr", "flashlight",
            "linterna", "battery", "bateria", "keyboard", "teclado", "launcher"
        )
    )

    private val dictionary: KnownDictionary by lazy { loadDictionary() }

    private fun loadDictionary(): KnownDictionary {
        return try {
            val raw = context.assets.open("known_packages.json").bufferedReader().use { it.readText() }
            val json = JSONObject(raw)
            val foldersJson = json.optJSONObject("folders")
            val folderNames = mutableMapOf<String, String>()
            folderNames.putAll(defaultFolderNames)
            foldersJson?.keys()?.forEach { key ->
                folderNames[key] = foldersJson.optString(key, key)
            }
            val pkgsJson = json.optJSONObject("packages")
            val pkgMap = mutableMapOf<String, String>()
            pkgsJson?.keys()?.forEach { pkg ->
                pkgMap[pkg] = pkgsJson.optString(pkg, FOLDER_OTHER_ID)
            }
            KnownDictionary(folderNames, pkgMap)
        } catch (_: Exception) {
            KnownDictionary(defaultFolderNames, emptyMap())
        }
    }

    override fun classify(
        app: AppMetadata,
        manualOverrides: Map<String, ClassifierOverrideEntity>
    ): ClassificationResult {
        manualOverrides[app.packageName]?.let { override ->
            return ClassificationResult(
                folderId = override.folderId,
                folderName = override.folderName,
                source = ClassificationSource.USER_OVERRIDE
            )
        }

        val androidFolderId = mapAndroidCategory(app.androidCategory)
        if (androidFolderId != null) {
            return ClassificationResult(
                folderId = androidFolderId,
                folderName = resolveFolderName(androidFolderId),
                source = ClassificationSource.ANDROID_CATEGORY
            )
        }

        dictionary.packageToFolder[app.packageName]?.let { knownFolderId ->
            return ClassificationResult(
                folderId = knownFolderId,
                folderName = resolveFolderName(knownFolderId),
                source = ClassificationSource.KNOWN_PACKAGE_JSON
            )
        }

        val keywordFolderId = matchKeywords(app.label, app.packageName)
        if (keywordFolderId != null) {
            return ClassificationResult(
                folderId = keywordFolderId,
                folderName = resolveFolderName(keywordFolderId),
                source = ClassificationSource.KEYWORD_RULE
            )
        }

        return ClassificationResult(
            folderId = FOLDER_OTHER_ID,
            folderName = FOLDER_OTHER_NAME,
            source = ClassificationSource.FALLBACK_OTHER
        )
    }

    override fun buildReorganizePreview(
        currentApps: List<AppEntryEntity>,
        metadataMap: Map<String, AppMetadata>,
        manualOverrides: Map<String, ClassifierOverrideEntity>,
        existingFolders: List<FolderEntity>,
        existingFrozen: List<FrozenAppEntity>
    ): ReorganizePreview {
        val customFoldersMap = existingFolders.filter { it.isCustom }.associateBy { it.id }

        // Unión lógica para contar carpetas correctamente entre visibles y congeladas
        val visiblePkgs = currentApps.map { it.packageName }.toSet()
        val frozenOnly = existingFrozen.filter { !visiblePkgs.contains(it.packageName) }

        val rawResults = HashMap<String, ClassificationResult>(currentApps.size + frozenOnly.size)

        fun evaluateItem(pkg: String, label: String, folderId: String, isManual: Boolean, category: Int) {
            if (isManual || manualOverrides.containsKey(pkg)) {
                val override = manualOverrides[pkg]
                val keptId = override?.folderId ?: folderId
                val keptName = override?.folderName
                    ?: existingFolders.firstOrNull { it.id == keptId }?.name
                    ?: resolveFolderName(keptId)
                rawResults[pkg] = ClassificationResult(keptId, keptName, ClassificationSource.USER_OVERRIDE)
            } else {
                val meta = metadataMap[pkg] ?: AppMetadata(pkg, label, category)
                rawResults[pkg] = classify(meta, manualOverrides)
            }
        }

        currentApps.forEach {
            evaluateItem(it.packageName, it.label, it.folderId, it.isManualFolder, it.category)
        }
        frozenOnly.forEach {
            evaluateItem(it.packageName, it.label, it.folderId, it.isManualFolder, it.category)
        }

        val totalCountsPerFolder = HashMap<String, Int>()
        rawResults.values.forEach { res ->
            totalCountsPerFolder[res.folderId] = (totalCountsPerFolder[res.folderId] ?: 0) + 1
        }

        val finalFolders = LinkedHashMap<String, FolderEntity>()
        customFoldersMap.values.forEach { finalFolders[it.id] = it }

        val updatedApps = ArrayList<AppEntryEntity>(currentApps.size)
        val assignments = ArrayList<FolderAssignment>(currentApps.size + frozenOnly.size)
        var movedCount = 0

        fun resolveFinalFolder(pkg: String, isManual: Boolean): Pair<String, String> {
            val candidate = rawResults[pkg]!!
            val finalId: String
            val finalName: String
            if (isManual) {
                finalId = candidate.folderId
                finalName = candidate.folderName
            } else {
                val count = totalCountsPerFolder[candidate.folderId] ?: 0
                if (candidate.folderId != FOLDER_OTHER_ID && count >= MIN_APPS_FOR_AUTO_FOLDER) {
                    finalId = candidate.folderId
                    finalName = candidate.folderName
                } else {
                    finalId = FOLDER_OTHER_ID
                    finalName = FOLDER_OTHER_NAME
                }
            }
            if (!finalFolders.containsKey(finalId)) {
                finalFolders[finalId] = FolderEntity(
                    id = finalId,
                    name = finalName,
                    sortOrder = folderSortOrder[finalId] ?: 50,
                    isCustom = customFoldersMap.containsKey(finalId)
                )
            }
            return finalId to finalName
        }

        for (app in currentApps) {
            val isManual = app.isManualFolder || manualOverrides.containsKey(app.packageName)
            val (finalId, finalName) = resolveFinalFolder(app.packageName, isManual)
            if (app.folderId != finalId) movedCount++
            assignments.add(
                FolderAssignment(
                    packageName = app.packageName,
                    label = app.label,
                    previousFolderId = app.folderId,
                    newFolderId = finalId,
                    newFolderName = finalName,
                    source = rawResults[app.packageName]!!.source
                )
            )
            updatedApps.add(app.copy(folderId = finalId, isManualFolder = isManual))
        }

        val updatedFrozen = existingFrozen.map { f ->
            val isManual = f.isManualFolder || manualOverrides.containsKey(f.packageName)
            val (finalId, finalName) = if (rawResults.containsKey(f.packageName)) {
                resolveFinalFolder(f.packageName, isManual)
            } else {
                val matchingVisible = updatedApps.firstOrNull { it.packageName == f.packageName }
                if (matchingVisible != null) {
                    matchingVisible.folderId to resolveFolderName(matchingVisible.folderId)
                } else {
                    f.folderId to resolveFolderName(f.folderId)
                }
            }
            if (!visiblePkgs.contains(f.packageName)) {
                if (f.folderId != finalId) movedCount++
                assignments.add(
                    FolderAssignment(
                        packageName = f.packageName,
                        label = f.label,
                        previousFolderId = f.folderId,
                        newFolderId = finalId,
                        newFolderName = finalName,
                        source = rawResults[f.packageName]?.source ?: ClassificationSource.FALLBACK_OTHER
                    )
                )
            }
            f.copy(folderId = finalId, isManualFolder = isManual)
        }

        if (!finalFolders.containsKey(FOLDER_OTHER_ID) &&
            (updatedApps.any { it.folderId == FOLDER_OTHER_ID } ||
                updatedFrozen.any { it.folderId == FOLDER_OTHER_ID })
        ) {
            finalFolders[FOLDER_OTHER_ID] = FolderEntity(
                id = FOLDER_OTHER_ID,
                name = FOLDER_OTHER_NAME,
                sortOrder = 999,
                isCustom = false
            )
        }

        val sortedFolders = finalFolders.values.sortedWith(
            compareBy<FolderEntity> { it.sortOrder }.thenBy { it.name.lowercase(Locale.getDefault()) }
        )

        return ReorganizePreview(
            folders = sortedFolders,
            updatedApps = updatedApps,
            updatedFrozenApps = updatedFrozen,
            assignments = assignments,
            movedCount = movedCount
        )
    }

    fun resolveFolderName(folderId: String): String {
        return dictionary.folderNames[folderId] ?: defaultFolderNames[folderId] ?: FOLDER_OTHER_NAME
    }

    private fun mapAndroidCategory(category: Int): String? {
        return when (category) {
            ApplicationInfo.CATEGORY_GAME -> "games"
            ApplicationInfo.CATEGORY_AUDIO,
            ApplicationInfo.CATEGORY_VIDEO,
            ApplicationInfo.CATEGORY_IMAGE -> "media"
            ApplicationInfo.CATEGORY_SOCIAL -> "social"
            ApplicationInfo.CATEGORY_NEWS -> "news"
            ApplicationInfo.CATEGORY_MAPS -> "travel"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "tools"
            else -> null
        }
    }

    private fun matchKeywords(label: String, packageName: String): String? {
        val normalizedLabel = normalizeText(label)
        val normalizedPkg = normalizeText(packageName.replace('.', ' ').replace('_', ' '))
        val combinedTokens = (normalizedLabel.split(' ') + normalizedPkg.split(' '))
            .filter { it.length >= 2 }

        for ((folderId, keywords) in keywordRules) {
            for (token in combinedTokens) {
                if (keywords.contains(token)) return folderId
                if (keywords.any { kw -> kw.length >= 4 && token.contains(kw) }) return folderId
            }
        }
        return null
    }

    private fun normalizeText(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed
            .replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
            .replace("[^a-z0-9 ]".toRegex(), " ")
            .trim()
    }
}
