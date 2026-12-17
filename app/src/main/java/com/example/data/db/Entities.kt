package com.example.data.db

import android.content.pm.ApplicationInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "app_entries")
data class AppEntryEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val componentName: String,
    val isSystemApp: Boolean,
    val folderId: String,
    val isManualFolder: Boolean = false,
    val position: Int = 0,
    val category: Int = ApplicationInfo.CATEGORY_UNDEFINED,
    val isSuspended: Boolean = false,
    val inSuspendList: Boolean = false,
    /** -1 = usar valor global, 0 = Congelar (pm disable-user), 1 = Suspender (pm suspend) */
    val freezeModeOverride: Int = -1,
    /** -1 = usar valor global, 0 = al cerrar, 1 = 1 min, 2 = 5 min, 3 = personalizado, 4 = nunca */
    val suspendModeOverride: Int = -1,
    val customDelaySeconds: Int = 120,
    val keepAliveException: Boolean = false,
    val lastUsedTimestamp: Long = 0L,
    val launchCount: Int = 0
)

/**
 * Tabla local persistente para apps congeladas con pm disable-user (que Android oculta de
 * LauncherApps / queryIntentActivities). Guarda nombre e icono reducido ANTES de congelar.
 */
@Entity(tableName = "frozen_apps")
data class FrozenAppEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val componentName: String,
    val iconPng: ByteArray? = null,
    val folderId: String,
    val isManualFolder: Boolean = false,
    val position: Int = 0,
    val category: Int = ApplicationInfo.CATEGORY_UNDEFINED,
    /** -1 = global, 0 = Congelar (pm disable-user), 1 = Suspender (pm suspend) */
    val freezeMode: Int = 0,
    /** -1 = global, 0 = al cerrar, 1 = 1 min, 2 = 5 min, 3 = personalizado, 4 = nunca */
    val reFreezeRule: Int = -1,
    val customDelaySeconds: Int = 120,
    val keepAliveException: Boolean = false,
    val isSystemApp: Boolean = false,
    val isCurrentlyFrozen: Boolean = true,
    val frozenAt: Long = System.currentTimeMillis(),
    val launchCount: Int = 0
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrozenAppEntity) return false
        return packageName == other.packageName &&
            label == other.label &&
            componentName == other.componentName &&
            folderId == other.folderId &&
            isManualFolder == other.isManualFolder &&
            position == other.position &&
            category == other.category &&
            freezeMode == other.freezeMode &&
            reFreezeRule == other.reFreezeRule &&
            customDelaySeconds == other.customDelaySeconds &&
            keepAliveException == other.keepAliveException &&
            isSystemApp == other.isSystemApp &&
            isCurrentlyFrozen == other.isCurrentlyFrozen &&
            frozenAt == other.frozenAt &&
            launchCount == other.launchCount &&
            (iconPng contentEquals other.iconPng)
    }

    override fun hashCode(): Int {
        var result = packageName.hashCode()
        result = 31 * result + label.hashCode()
        result = 31 * result + folderId.hashCode()
        result = 31 * result + position
        result = 31 * result + freezeMode
        result = 31 * result + reFreezeRule
        result = 31 * result + isCurrentlyFrozen.hashCode()
        result = 31 * result + launchCount
        result = 31 * result + (iconPng?.contentHashCode() ?: 0)
        return result
    }
}

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val isCustom: Boolean = false,
    /** Ancho guardado de la ventana flotante en dp (0 = calcular según sizePreset). */
    val windowWidthDp: Int = 0,
    /** Alto guardado de la ventana flotante en dp (0 = calcular según sizePreset). */
    val windowHeightDp: Int = 0,
    /** 0 = Pequeño, 1 = Mediano, 2 = Grande, 3 = Personalizado */
    val sizePreset: Int = PRESET_MEDIUM,
    /** 0 = Manual (arrastrando), 1 = Alfabético, 2 = Más usados */
    val sortMode: Int = SORT_MANUAL,
    /** Ancho en celdas en escritorio (0 = usar ajuste global, 1..2). */
    val minimizedSpanX: Int = 0,
    /** Alto en celdas en escritorio (0 = usar ajuste global, 1..2). */
    val minimizedSpanY: Int = 0,
    /** Escala de texto del título de la carpeta (0f = usar ajuste global, 0.75..1.50). */
    val titleScaleOverride: Float = 0f,
    /** true si la carpeta exige autenticación para abrirse y muestra candado en el escritorio. */
    val isLocked: Boolean = false
) {
    companion object {
        const val PRESET_SMALL = 0
        const val PRESET_MEDIUM = 1
        const val PRESET_LARGE = 2
        const val PRESET_CUSTOM = 3

        const val SORT_MANUAL = 0
        const val SORT_ALPHABETICAL = 1
        const val SORT_MOST_USED = 2
    }
}

@Entity(tableName = "classifier_overrides")
data class ClassifierOverrideEntity(
    @PrimaryKey val packageName: String,
    val folderId: String,
    val folderName: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "pending_suspends")
data class PendingSuspendEntity(
    @PrimaryKey val packageName: String,
    val triggerAtMillis: Long
)

/**
 * Elemento posicionado en la cuadrícula del escritorio: app 1x1, carpeta (1x1, 2x1, 2x2)
 * o widget propio multicelda (Reloj, Notas Markdown, Rendimiento).
 * Se permiten huecos libres en cualquier página, columna y fila.
 */
@Entity(tableName = "desktop_items")
data class DesktopItemEntity(
    @PrimaryKey val id: String,
    val itemType: String,
    val packageName: String? = null,
    val folderId: String? = null,
    val page: Int,
    val column: Int,
    val row: Int,
    val spanX: Int = 1,
    val spanY: Int = 1,
    val widgetType: String? = null,
    val widgetConfigJson: String? = null,
    val zOrder: Int = 0
) {
    companion object {
        const val TYPE_APP = "app"
        const val TYPE_FOLDER = "folder"
        const val TYPE_WIDGET = "widget"
        const val NO_FOLDER_ID = ""

        fun appId(packageName: String): String = "app:$packageName"
        fun folderId(folderId: String): String = "folder:$folderId"
        fun widgetId(uuid: String): String = "widget:$uuid"
    }
}

/**
 * Registro diario de RAM liberada (en kB) al congelar/detener aplicaciones,
 * usado para el gráfico de barras de los últimos 7 días en el Centro de optimización.
 */
@Entity(tableName = "freed_ram_daily")
data class FreedRamDailyEntity(
    @PrimaryKey val dateKey: String,
    val freedKb: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Receptores BOOT_COMPLETED desactivados desde el Centro de optimización,
 * guardados para poder restaurar todos de forma segura y reversible.
 */
@Entity(tableName = "disabled_boot_receivers")
data class DisabledBootReceiverEntity(
    @PrimaryKey val componentFlattened: String,
    val packageName: String,
    val receiverClass: String,
    val appLabel: String,
    val disabledAtMs: Long = System.currentTimeMillis()
)

/**
 * Historial local de aperturas de aplicaciones desde el launcher (v4b: Escritorio inteligente).
 * Se escribe por lotes en segundo plano y conserva como máximo 90 días.
 */
@Entity(
    tableName = "app_launch_events",
    indices = [
        Index(value = ["timestampMs"]),
        Index(value = ["packageName"])
    ]
)
data class AppLaunchEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val packageName: String,
    val timestampMs: Long,
    /** Hora del día local (0..23) al abrir la aplicación. */
    val hourOfDay: Int,
    /** true si fue sábado o domingo; false en días laborables. */
    val isWeekend: Boolean
)

/**
 * Aplicaciones excluidas del Escritorio inteligente: nunca se registran ni se sugieren.
 */
@Entity(tableName = "smart_desktop_excluded")
data class SmartDesktopExcludedEntity(
    @PrimaryKey val packageName: String,
    val addedAtMs: Long = System.currentTimeMillis()
)

/**
 * Aplicaciones ocultas en el Espacio privado (v4c).
 * Desaparecen del escritorio, cajón, buscador, barra de apps, widgets inteligentes y carpetas.
 */
@Entity(tableName = "hidden_apps")
data class HiddenAppEntity(
    @PrimaryKey val packageName: String,
    val hiddenAtMs: Long = System.currentTimeMillis()
)

