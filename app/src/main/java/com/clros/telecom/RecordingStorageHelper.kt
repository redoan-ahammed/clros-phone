package com.clros.telecom

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.clros.data.RecordingStorageLocation
import com.clros.data.SecureSessionStore
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PublishedRecording(
    val storedPath: String,
    val sizeBytes: Long,
    val isPublicMediaStore: Boolean,
    val locationLabel: String = RecordingStorageHelper.PUBLIC_DISPLAY_FOLDER
)

/**
 * Publishes completed `.awb` call recordings into the user's selected save destination:
 * - [RecordingStorageLocation.PHONE_STORAGE]: Public `Music/Call Records` folder via Scoped Storage
 *   ([MediaStore.Audio.Media]) on Android 10+ (API 29+), or zero-permission app external folder on 8–9.
 * - [RecordingStorageLocation.APP_INTERNAL]: Private internal app folder (`filesDir/recordings`).
 * - [RecordingStorageLocation.CUSTOM_FOLDER]: User-selected folder chosen via Storage Access Framework.
 */
object RecordingStorageHelper {

    private const val TAG = "RecordingStorageHelper"

    const val PUBLIC_SUBFOLDER = "Call Records"
    val PUBLIC_RELATIVE_PATH: String = "${Environment.DIRECTORY_MUSIC}/$PUBLIC_SUBFOLDER"
    const val PUBLIC_DISPLAY_FOLDER: String = "Music/Call Records"
    const val LEGACY_DISPLAY_FOLDER: String = "App storage / Call Records"
    const val APP_INTERNAL_DISPLAY_FOLDER: String = "App private memory"

    fun isPublicScopedStorageSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun isContentUri(storedPath: String): Boolean {
        return storedPath.startsWith("content://", ignoreCase = true)
    }

    fun mimeTypeForExtension(extension: String): String {
        return when (extension.lowercase(Locale.US)) {
            "awb" -> "audio/amr-wb"
            "amr" -> "audio/amr"
            "m4a", "mp4" -> "audio/mp4"
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            else -> "audio/amr-wb"
        }
    }

    /**
     * Builds a clean, filesystem-safe filename for `Music/Call Records` such as
     * `CLros_Rahim_01712345678_20261128_143025.awb`.
     */
    fun buildPublicFileName(
        callerName: String?,
        callerNumber: String,
        isSim: Boolean,
        extension: String = "awb",
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        val cleanExt = extension.trim().trimStart('.').lowercase(Locale.US).ifBlank { "awb" }
        val safeName = callerName
            ?.trim()
            ?.replace(Regex("[^\\p{L}\\p{N}\\s-]"), "")
            ?.replace(Regex("\\s+"), "_")
            ?.take(24)
            .orEmpty()
        val safeNumber = callerNumber
            .filter { it.isDigit() || it == '+' }
            .replace("+", "")
            .takeLast(14)
        val label = when {
            safeName.isNotBlank() && safeNumber.isNotBlank() && !safeName.equals(safeNumber, ignoreCase = true) ->
                "${safeName}_$safeNumber"
            safeName.isNotBlank() -> safeName
            safeNumber.isNotBlank() -> safeNumber
            else -> if (isSim) "SIM_Call" else "SIP_Call"
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMillis))
        val prefix = if (isSim) "CLros" else "CLros_SIP"
        return "${prefix}_${label}_$stamp.$cleanExt"
    }

    /**
     * Routes completed [sourceFile] to the user's preferred recording save location stored in
     * [SecureSessionStore]. Falls back cleanly to public Music/App internal storage if a custom
     * folder permission was revoked.
     */
    fun publishRecording(
        context: Context,
        sourceFile: File,
        callerName: String?,
        callerNumber: String,
        isSim: Boolean,
        timestampMillis: Long = System.currentTimeMillis(),
        locationOverride: RecordingStorageLocation? = null,
        customTreeUriOverride: String? = null
    ): PublishedRecording {
        val appContext = context.applicationContext
        val location = locationOverride ?: SecureSessionStore(appContext).getRecordingStorageLocation()
        return when (location) {
            RecordingStorageLocation.APP_INTERNAL -> saveToPrivateInternalStorage(
                appContext = appContext,
                sourceFile = sourceFile,
                callerName = callerName,
                callerNumber = callerNumber,
                isSim = isSim,
                timestampMillis = timestampMillis
            )
            RecordingStorageLocation.CUSTOM_FOLDER -> {
                val store = if (customTreeUriOverride == null) SecureSessionStore(appContext) else null
                val customUriStr = customTreeUriOverride ?: store?.getRecordingCustomTreeUri()
                val customLabel = store?.getRecordingCustomFolderLabel() ?: "Selected folder"
                if (!customUriStr.isNullOrBlank()) {
                    val savedCustom = saveToCustomTreeFolder(
                        appContext = appContext,
                        treeUri = Uri.parse(customUriStr),
                        folderLabel = customLabel,
                        sourceFile = sourceFile,
                        callerName = callerName,
                        callerNumber = callerNumber,
                        isSim = isSim,
                        timestampMillis = timestampMillis
                    )
                    if (savedCustom != null) return savedCustom
                }
                publishRecordingToPublicFolder(
                    context = appContext,
                    sourceFile = sourceFile,
                    callerName = callerName,
                    callerNumber = callerNumber,
                    isSim = isSim,
                    timestampMillis = timestampMillis
                )
            }
            RecordingStorageLocation.PHONE_STORAGE -> publishRecordingToPublicFolder(
                context = appContext,
                sourceFile = sourceFile,
                callerName = callerName,
                callerNumber = callerNumber,
                isSim = isSim,
                timestampMillis = timestampMillis
            )
        }
    }

    private fun saveToPrivateInternalStorage(
        appContext: Context,
        sourceFile: File,
        callerName: String?,
        callerNumber: String,
        isSim: Boolean,
        timestampMillis: Long
    ): PublishedRecording {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return PublishedRecording(
                storedPath = sourceFile.absolutePath,
                sizeBytes = sourceFile.length().coerceAtLeast(0L),
                isPublicMediaStore = false,
                locationLabel = APP_INTERNAL_DISPLAY_FOLDER
            )
        }
        val ext = sourceFile.extension.ifBlank { "awb" }
        val displayName = buildPublicFileName(
            callerName = callerName,
            callerNumber = callerNumber,
            isSim = isSim,
            extension = ext,
            timestampMillis = timestampMillis
        )
        val recDir = File(appContext.filesDir, "recordings").apply { mkdirs() }
        val targetFile = File(recDir, displayName)
        return try {
            if (sourceFile.absolutePath != targetFile.absolutePath) {
                sourceFile.copyTo(targetFile, overwrite = true)
                if (targetFile.exists() && targetFile.length() > 0L) {
                    runCatching { sourceFile.delete() }
                }
            }
            val finalFile = if (targetFile.exists() && targetFile.length() > 0L) targetFile else sourceFile
            PublishedRecording(
                storedPath = finalFile.absolutePath,
                sizeBytes = finalFile.length(),
                isPublicMediaStore = false,
                locationLabel = APP_INTERNAL_DISPLAY_FOLDER
            )
        } catch (err: Exception) {
            Log.w(TAG, "Unable to copy recording to internal storage; keeping file", err)
            PublishedRecording(
                storedPath = sourceFile.absolutePath,
                sizeBytes = sourceFile.length(),
                isPublicMediaStore = false,
                locationLabel = APP_INTERNAL_DISPLAY_FOLDER
            )
        }
    }

    private fun saveToCustomTreeFolder(
        appContext: Context,
        treeUri: Uri,
        folderLabel: String,
        sourceFile: File,
        callerName: String?,
        callerNumber: String,
        isSim: Boolean,
        timestampMillis: Long
    ): PublishedRecording? {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) return null
        val ext = sourceFile.extension.ifBlank { "awb" }
        val displayName = buildPublicFileName(
            callerName = callerName,
            callerNumber = callerNumber,
            isSim = isSim,
            extension = ext,
            timestampMillis = timestampMillis
        )
        val mimeType = mimeTypeForExtension(ext)
        val resolver = appContext.contentResolver
        var createdDocUri: Uri? = null
        return try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            createdDocUri = DocumentsContract.createDocument(resolver, parentDocUri, mimeType, displayName)
                ?: return null
            var copiedBytes = 0L
            resolver.openOutputStream(createdDocUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    copiedBytes = input.copyTo(out)
                }
                out.flush()
            } ?: throw IllegalStateException("Unable to open custom folder output stream")
            if (copiedBytes <= 0L) {
                throw IllegalStateException("Copied 0 bytes into custom folder")
            }
            runCatching { sourceFile.delete() }
            PublishedRecording(
                storedPath = createdDocUri.toString(),
                sizeBytes = copiedBytes,
                isPublicMediaStore = true,
                locationLabel = folderLabel
            )
        } catch (err: Exception) {
            Log.w(TAG, "Failed saving recording into custom SAF folder", err)
            createdDocUri?.let { docUri ->
                runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
            }
            null
        }
    }

    /**
     * Copies [sourceFile] into the public `Music/Call Records` folder via Scoped Storage
     * [MediaStore.Audio.Media] on Android 10+ (API 29+), or into zero-permission app-managed
     * storage on Android 8–9 (API 26–28), and deletes the temporary [sourceFile] on success.
     */
    fun publishRecordingToPublicFolder(
        context: Context,
        sourceFile: File,
        callerName: String?,
        callerNumber: String,
        isSim: Boolean,
        timestampMillis: Long = System.currentTimeMillis()
    ): PublishedRecording {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return PublishedRecording(
                storedPath = sourceFile.absolutePath,
                sizeBytes = sourceFile.length().coerceAtLeast(0L),
                isPublicMediaStore = false
            )
        }

        val appContext = context.applicationContext
        val ext = sourceFile.extension.ifBlank { "awb" }
        val displayName = buildPublicFileName(
            callerName = callerName,
            callerNumber = callerNumber,
            isSim = isSim,
            extension = ext,
            timestampMillis = timestampMillis
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return saveToAppManagedDirectory(appContext, sourceFile, displayName)
        }

        val resolver = appContext.contentResolver
        val mimeType = mimeTypeForExtension(ext)
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.TITLE, displayName.substringBeforeLast('.'))
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, PUBLIC_RELATIVE_PATH)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.DATE_ADDED, timestampMillis / 1000L)
            put(MediaStore.Audio.Media.DATE_MODIFIED, timestampMillis / 1000L)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        var insertedUri: Uri? = null
        return try {
            insertedUri = resolver.insert(collection, values)
            if (insertedUri == null) {
                Log.w(TAG, "MediaStore insert returned null; keeping local file ${sourceFile.name}")
                return PublishedRecording(
                    storedPath = sourceFile.absolutePath,
                    sizeBytes = sourceFile.length(),
                    isPublicMediaStore = false
                )
            }

            var copiedBytes = 0L
            resolver.openOutputStream(insertedUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    copiedBytes = input.copyTo(out)
                }
                out.flush()
            } ?: throw IllegalStateException("Unable to open MediaStore output stream")

            if (copiedBytes <= 0L) {
                throw IllegalStateException("Copied 0 bytes into MediaStore")
            }

            val finalizeValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(insertedUri, finalizeValues, null, null)

            // Clean up temporary internal file now that the public Music/Call Records copy is ready
            runCatching { sourceFile.delete() }

            PublishedRecording(
                storedPath = insertedUri.toString(),
                sizeBytes = copiedBytes,
                isPublicMediaStore = true,
                locationLabel = PUBLIC_DISPLAY_FOLDER
            )
        } catch (err: Exception) {
            Log.w(TAG, "Failed publishing recording to $PUBLIC_DISPLAY_FOLDER; keeping local copy", err)
            insertedUri?.let { uri -> runCatching { resolver.delete(uri, null, null) } }
            PublishedRecording(
                storedPath = sourceFile.absolutePath,
                sizeBytes = sourceFile.length(),
                isPublicMediaStore = false
            )
        }
    }

    private fun saveToAppManagedDirectory(
        appContext: Context,
        sourceFile: File,
        displayName: String
    ): PublishedRecording {
        val baseDir = appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appContext.filesDir
        val targetDir = File(baseDir, PUBLIC_SUBFOLDER).apply { mkdirs() }
        val targetFile = File(targetDir, displayName)
        return try {
            sourceFile.copyTo(targetFile, overwrite = true)
            if (targetFile.exists() && targetFile.length() > 0L) {
                if (sourceFile.absolutePath != targetFile.absolutePath) {
                    runCatching { sourceFile.delete() }
                }
                PublishedRecording(
                    storedPath = targetFile.absolutePath,
                    sizeBytes = targetFile.length(),
                    isPublicMediaStore = false,
                    locationLabel = LEGACY_DISPLAY_FOLDER
                )
            } else {
                PublishedRecording(
                    storedPath = sourceFile.absolutePath,
                    sizeBytes = sourceFile.length(),
                    isPublicMediaStore = false,
                    locationLabel = LEGACY_DISPLAY_FOLDER
                )
            }
        } catch (err: Exception) {
            Log.w(TAG, "Unable to copy recording to app-managed folder; keeping local copy", err)
            PublishedRecording(
                storedPath = sourceFile.absolutePath,
                sizeBytes = sourceFile.length(),
                isPublicMediaStore = false,
                locationLabel = LEGACY_DISPLAY_FOLDER
            )
        }
    }

    fun existsAndValid(context: Context, storedPath: String, minBytes: Long = 32L): Boolean {
        if (storedPath.isBlank()) return false
        return if (isContentUri(storedPath)) {
            runCatching {
                val uri = Uri.parse(storedPath)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    val len = afd.length
                    len < 0L || len >= minBytes
                } ?: false
            }.getOrDefault(false)
        } else {
            val file = File(storedPath)
            file.exists() && file.length() >= minBytes
        }
    }

    fun setMediaPlayerDataSource(context: Context, player: MediaPlayer, storedPath: String) {
        if (isContentUri(storedPath)) {
            player.setDataSource(context.applicationContext, Uri.parse(storedPath))
        } else {
            player.setDataSource(storedPath)
        }
    }

    fun extractDurationSecondsOrZero(context: Context, storedPath: String): Int {
        if (storedPath.isBlank()) return 0
        val retriever = MediaMetadataRetriever()
        return try {
            if (isContentUri(storedPath)) {
                retriever.setDataSource(context.applicationContext, Uri.parse(storedPath))
            } else {
                val file = File(storedPath)
                if (!file.exists() || file.length() <= 32L) return 0
                retriever.setDataSource(file.absolutePath)
            }
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (ms > 0L) ((ms + 500L) / 1000L).toInt().coerceAtLeast(1) else 0
        } catch (_: Exception) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun deleteRecording(context: Context, storedPath: String): Boolean {
        if (storedPath.isBlank()) return false
        val appCtx = context.applicationContext
        return runCatching {
            if (isContentUri(storedPath)) {
                val uri = Uri.parse(storedPath)
                if (DocumentsContract.isDocumentUri(appCtx, uri)) {
                    DocumentsContract.deleteDocument(appCtx.contentResolver, uri)
                } else {
                    appCtx.contentResolver.delete(uri, null, null) > 0
                }
            } else {
                val file = File(storedPath)
                if (file.exists()) file.delete() else false
            }
        }.getOrDefault(false)
    }
}
