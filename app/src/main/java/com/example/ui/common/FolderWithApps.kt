package com.example.ui.common

import com.example.data.db.AppEntryEntity
import com.example.data.db.FolderEntity

data class FolderWithApps(
    val folder: FolderEntity,
    val apps: List<AppEntryEntity>
) {
    val hasSuspendedApps: Boolean get() = apps.any { it.isSuspended }
}
