package com.example.classifier

import com.example.data.db.AppEntryEntity
import com.example.data.db.ClassifierOverrideEntity
import com.example.data.db.FolderEntity
import com.example.data.db.FrozenAppEntity

/**
 * Interfaz estable para clasificar apps en carpetas.
 * Diseñada para poder sustituir la implementación en Kotlin por un motor en Rust vía JNI
 * en futuras versiones sin cambiar el resto de la arquitectura del launcher.
 */
interface AppClassifier {

    data class AppMetadata(
        val packageName: String,
        val label: String,
        val androidCategory: Int
    )

    enum class ClassificationSource {
        USER_OVERRIDE,
        ANDROID_CATEGORY,
        KNOWN_PACKAGE_JSON,
        KEYWORD_RULE,
        FALLBACK_OTHER
    }

    data class ClassificationResult(
        val folderId: String,
        val folderName: String,
        val source: ClassificationSource
    )

    data class FolderAssignment(
        val packageName: String,
        val label: String,
        val previousFolderId: String,
        val newFolderId: String,
        val newFolderName: String,
        val source: ClassificationSource
    )

    data class ReorganizePreview(
        val folders: List<FolderEntity>,
        val updatedApps: List<AppEntryEntity>,
        val updatedFrozenApps: List<FrozenAppEntity>,
        val assignments: List<FolderAssignment>,
        val movedCount: Int
    )

    fun classify(
        app: AppMetadata,
        manualOverrides: Map<String, ClassifierOverrideEntity>
    ): ClassificationResult

    fun buildReorganizePreview(
        currentApps: List<AppEntryEntity>,
        metadataMap: Map<String, AppMetadata>,
        manualOverrides: Map<String, ClassifierOverrideEntity>,
        existingFolders: List<FolderEntity>,
        existingFrozen: List<FrozenAppEntity> = emptyList()
    ): ReorganizePreview
}
