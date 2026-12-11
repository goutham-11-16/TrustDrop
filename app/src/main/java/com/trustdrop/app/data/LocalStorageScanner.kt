package com.trustdrop.app.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** A readable file discovered in local shared/MediaStore/USB storage for the built-in TV picker. */
data class LocalStorageEntry(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val sizeLabel: String,
    val sourceLabel: String,
    val contentUri: String,
    val category: FileCategory,
    val mimeLabel: String,
    val modifiedSec: Long,
) {
    fun toPickedFileItem(): PickedFileItem = PickedFileItem(
        id = "picked_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}",
        name = name,
        sizeBytes = sizeBytes,
        sizeLabel = sizeLabel,
        category = category,
        mimeLabel = mimeLabel,
        contentUri = contentUri,
    )
}

/**
 * Returns true only when a real Storage Access Framework file picker activity exists.
 * Android TV / Google TV ships `com.google.android.tv.frameworkpackagestubs` (`Stubs$DocumentsStub`),
 * which resolves `OPEN_DOCUMENT` only to display "No application can handle this action".
 */
fun hasRealDocumentPicker(context: Context): Boolean {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }
    return runCatching {
        context.packageManager.queryIntentActivities(intent, 0).any { info ->
            val pkg = info.activityInfo?.packageName.orEmpty()
            pkg.isNotBlank() &&
                pkg != "com.google.android.tv.frameworkpackagestubs" &&
                pkg != "com.android.packageinstaller"
        }
    }.getOrDefault(false)
}

fun requiredStorageReadPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
        )
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

fun hasAnyStorageReadPermission(context: Context): Boolean {
    val perms = requiredStorageReadPermissions()
    return perms.any { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Enumerates user-accessible files from direct shared directories (including TrustDrop downloads
 * and mounted USB drives) plus MediaStore tables, deduplicated and sorted newest first.
 */
suspend fun scanLocalStorageEntries(
    context: Context,
    maxFiles: Int = 250,
): List<LocalStorageEntry> = withContext(Dispatchers.IO) {
    val results = ArrayList<LocalStorageEntry>()
    val seenKeys = HashSet<String>()

    fun addEntry(
        name: String,
        sizeBytes: Long,
        sourceLabel: String,
        contentUri: String,
        modifiedSec: Long,
    ) {
        if (name.isBlank() || name.startsWith(".") || sizeBytes <= 0L) return
        val dedupeKey = "${name.lowercase()}|$sizeBytes"
        if (!seenKeys.add(dedupeKey)) return
        val ext = name.substringAfterLast('.', "FILE").uppercase().take(8)
        results.add(
            LocalStorageEntry(
                id = "${dedupeKey}|${results.size}",
                name = name,
                sizeBytes = sizeBytes,
                sizeLabel = formatStorageBytes(sizeBytes),
                sourceLabel = sourceLabel,
                contentUri = contentUri,
                category = categoryForExtension(ext),
                mimeLabel = ext,
                modifiedSec = modifiedSec,
            ),
        )
    }

    // 1. Direct filesystem folders (works on Android 8-12 with READ_EXTERNAL_STORAGE and app folders on all versions)
    val rootsToScan = buildList {
        @Suppress("DEPRECATION")
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        if (extRoot != null) {
            add("TrustDrop" to File(extRoot, "Download/TrustDrop"))
            add("Downloads" to File(extRoot, "Download"))
            add("Movies" to File(extRoot, "Movies"))
            add("Documents" to File(extRoot, "Documents"))
            add("Pictures" to File(extRoot, "Pictures"))
            add("DCIM" to File(extRoot, "DCIM"))
            add("Music" to File(extRoot, "Music"))
            add("Internal" to extRoot)
        }
        File("/storage").listFiles()?.forEach { vol ->
            val vName = vol.name
            if (vol.isDirectory && vName != "emulated" && vName != "self" && vol.canRead()) {
                add("USB ($vName)" to vol)
            }
        }
        add("App Storage" to File(context.filesDir, "received"))
    }

    fun scanDir(dir: File, sourceLabel: String, depth: Int) {
        if (results.size >= maxFiles || !dir.exists() || !dir.isDirectory || !dir.canRead()) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (results.size >= maxFiles) break
            if (child.name.startsWith(".")) continue
            if (child.isFile && child.canRead()) {
                addEntry(
                    name = child.name,
                    sizeBytes = child.length(),
                    sourceLabel = sourceLabel,
                    contentUri = Uri.fromFile(child).toString(),
                    modifiedSec = child.lastModified() / 1000L,
                )
            } else if (child.isDirectory && depth > 0 && child.name != "Android") {
                scanDir(child, sourceLabel, depth - 1)
            }
        }
    }

    rootsToScan.forEach { (label, dir) ->
        val depth = if (label == "Internal") 0 else 2
        scanDir(dir, label, depth)
    }

    // 2. MediaStore queries (especially helpful on Android 11+ scoped storage & Downloads)
    val mediaUris = buildList<Pair<String, Uri>> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add("Downloads" to MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        }
        add("Videos" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        add("Photos" to MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        add("Audio" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        add("Files" to MediaStore.Files.getContentUri("external"))
    }

    val projection = buildList {
        add(MediaStore.MediaColumns._ID)
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        add(MediaStore.MediaColumns.SIZE)
        add(MediaStore.MediaColumns.DATE_MODIFIED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
    }.toTypedArray()

    for ((fallbackLabel, tableUri) in mediaUris) {
        if (results.size >= maxFiles) break
        runCatching {
            context.contentResolver.query(
                tableUri,
                projection,
                "${MediaStore.MediaColumns.SIZE} > 0",
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    -1
                }
                while (cursor.moveToNext() && results.size < maxFiles) {
                    val rowId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    if (rowId < 0L) continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    if (name.isBlank() || size <= 0L) continue
                    val mod = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                    val rel = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                    val sourceLabel = when {
                        rel.contains("TrustDrop", ignoreCase = true) -> "TrustDrop"
                        rel.contains("Download", ignoreCase = true) -> "Downloads"
                        rel.contains("Movies", ignoreCase = true) -> "Movies"
                        rel.contains("Documents", ignoreCase = true) -> "Documents"
                        rel.contains("Pictures", ignoreCase = true) || rel.contains("DCIM", ignoreCase = true) -> "Photos"
                        else -> fallbackLabel
                    }
                    val itemUri = ContentUris.withAppendedId(tableUri, rowId).toString()
                    addEntry(
                        name = name,
                        sizeBytes = size,
                        sourceLabel = sourceLabel,
                        contentUri = itemUri,
                        modifiedSec = mod,
                    )
                }
            }
        }
    }

    results.sortedByDescending { it.modifiedSec }
}

private fun categoryForExtension(ext: String): FileCategory = when (ext.uppercase()) {
    "JPG", "JPEG", "PNG", "WEBP", "HEIC", "GIF", "BMP" -> FileCategory.IMAGE
    "MP4", "MKV", "MOV", "WEBM", "AVI" -> FileCategory.VIDEO
    "PDF", "DOC", "DOCX", "TXT", "XLSX", "PPTX", "CSV" -> FileCategory.DOCUMENT
    else -> FileCategory.ARCHIVE
}

private fun formatStorageBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
