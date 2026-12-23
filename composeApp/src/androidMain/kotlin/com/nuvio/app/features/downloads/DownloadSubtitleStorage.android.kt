package com.nuvio.app.features.downloads

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import java.io.File
import java.net.URI

/**
 * Subtitles live beside the video, same folder and basename, wherever the
 * video ended up: internal staging, the default public Download/Nuvio
 * folder (MediaStore), or the user-picked external folder (SAF tree).
 */
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val videoUri = localVideoUri
    private val videoFile: File? = if (localVideoUri.startsWith("file:")) {
        runCatching { File(URI(localVideoUri)) }.getOrNull()
    } else {
        null
    }
    private val context get() = DownloadsPlatformDownloader.contextOrNull()
    private val isMediaStore: Boolean =
        localVideoUri.startsWith("content:") &&
            runCatching { Uri.parse(localVideoUri).authority }.getOrNull() == MediaStore.AUTHORITY

    actual fun videoBaseName(): String {
        videoFile?.let { return it.name.substringBeforeLast('.').ifBlank { "download" } }
        val displayName = queryDisplayName(Uri.parse(videoUri))
            ?: Uri.decode(Uri.parse(videoUri).lastPathSegment.orEmpty()).substringAfterLast('/')
        return displayName.substringBeforeLast('.').ifBlank { "download" }
    }

    actual fun read(fileName: String): String? {
        videoFile?.let { video ->
            return runCatching {
                AtomicFile(File(video.parentFile, fileName)).readFully().decodeToString()
            }.getOrNull()
        }
        val uri = siblingUri(fileName) ?: return null
        return runCatching {
            context?.contentResolver?.openInputStream(uri)?.use {
                it.readBytes().decodeToString()
            }
        }.getOrNull()
    }

    actual fun readLegacyManifest(): String? {
        val video = videoFile ?: return null
        val legacy = File(video.path + ".subtitles", "manifest.json")
        return runCatching { AtomicFile(legacy).readFully().decodeToString() }.getOrNull()
    }

    actual fun write(fileName: String, text: String) {
        videoFile?.let { video ->
            val directory = video.parentFile ?: File(".")
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create download folder" }
            val file = AtomicFile(File(directory, fileName))
            val output = file.startWrite()
            try {
                output.write(text.toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (error: Throwable) {
                file.failWrite(output)
                throw error
            }
            return
        }
        val resolver = checkNotNull(context?.contentResolver) { "Downloads are not initialized" }
        val existing = siblingUri(fileName)
        val target = existing ?: createSibling(fileName)
            ?: error("Cannot create subtitle file beside the video")
        resolver.openOutputStream(target, "wt")?.use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
        } ?: error("Cannot write subtitle file beside the video")
        if (isMediaStore && Build.VERSION.SDK_INT >= 29) {
            runCatching {
                resolver.update(
                    target,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
            }
        }
    }

    actual fun localFileUri(fileName: String): String? {
        videoFile?.let { video ->
            File(video.parentFile, fileName).takeIf { it.isFile }
                ?.let { return it.toURI().toString() }
            // Legacy layout: <video>.subtitles/<n>.<ext>
            return File(File(video.path + ".subtitles"), fileName)
                .takeIf { it.isFile }?.toURI()?.toString()
        }
        return siblingUri(fileName)?.toString()
    }

    actual fun listSiblingFileNames(): List<String> {
        videoFile?.let { video ->
            return video.parentFile?.listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                .orEmpty()
        }
        return siblingDocuments().map { it.second }
    }

    actual fun remove() {
        val baseName = videoBaseName()
        videoFile?.let { video ->
            video.parentFile?.listFiles()?.forEach { file ->
                if (file.isFile && file.name != video.name &&
                    (file.name.startsWith("$baseName.") || file.name == "$baseName.subtitles.json")
                ) {
                    file.delete()
                }
            }
            File(video.path + ".subtitles").deleteRecursively()
            return
        }
        val resolver = context?.contentResolver ?: return
        siblingDocuments().forEach { (uri, name) ->
            if (name.startsWith("$baseName.")) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                    .getOrElse { runCatching { resolver.delete(uri, null, null) } }
            }
        }
    }

    // -- content:// siblings -------------------------------------------------

    private fun siblingUri(fileName: String): Uri? {
        val siblings = siblingDocuments()
        siblings.firstOrNull { it.second == fileName }?.let { return it.first }
        // Legacy duplicates written before the MIME fix: MediaStore stored
        // "<episode>.srt" as "<episode>.srt.txt" / "<episode>.srt (1).txt".
        // Recognise them as the same file so a retry reuses/overwrites the
        // existing copy instead of downloading the subtitle again.
        val legacy = Regex(
            "^" + Regex.escape(fileName) + "( \\(\\d+\\))?\\.txt$",
        )
        return siblings.firstOrNull { legacy.matches(it.second) }?.first
    }

    private fun siblingDocuments(): List<Pair<Uri, String>> {
        val resolver = context?.contentResolver ?: return emptyList()
        val uri = Uri.parse(videoUri)
        return runCatching {
            if (isMediaStore) {
                val relativePath = queryRelativePath(uri) ?: return@runCatching emptyList()
                val collection = if (Build.VERSION.SDK_INT >= 29) {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    return@runCatching emptyList()
                }
                val result = mutableListOf<Pair<Uri, String>>()
                resolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(relativePath),
                    null,
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        result += ContentUris.withAppendedId(collection, cursor.getLong(idIndex)) to
                            cursor.getString(nameIndex).orEmpty()
                    }
                }
                result
            } else {
                val treeDocumentId = DocumentsContract.getTreeDocumentId(uri)
                val documentId = DocumentsContract.getDocumentId(uri)
                val parentId = documentId.substringBeforeLast('/', treeDocumentId)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parentId)
                val result = mutableListOf<Pair<Uri, String>>()
                resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndexOrThrow(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    )
                    val nameIndex = cursor.getColumnIndexOrThrow(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    )
                    while (cursor.moveToNext()) {
                        result += DocumentsContract.buildDocumentUriUsingTree(
                            uri,
                            cursor.getString(idIndex),
                        ) to cursor.getString(nameIndex).orEmpty()
                    }
                }
                result
            }
        }.getOrDefault(emptyList())
    }

    private fun createSibling(fileName: String): Uri? {
        val resolver = context?.contentResolver ?: return null
        val uri = Uri.parse(videoUri)
        return runCatching {
            if (isMediaStore) {
                if (Build.VERSION.SDK_INT < 29) return@runCatching null
                val relativePath = queryRelativePath(uri) ?: return@runCatching null
                val collection = MediaStore.Downloads.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
                resolver.insert(
                    collection,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, subtitleMimeType(fileName))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    },
                )
            } else {
                val treeDocumentId = DocumentsContract.getTreeDocumentId(uri)
                val documentId = DocumentsContract.getDocumentId(uri)
                val parentId = documentId.substringBeforeLast('/', treeDocumentId)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(uri, parentId)
                DocumentsContract.createDocument(
                    resolver,
                    parentUri,
                    subtitleMimeType(fileName),
                    fileName,
                )
            }
        }.getOrNull()
    }

    private fun queryDisplayName(uri: Uri): String? {
        val resolver = context?.contentResolver ?: return null
        return runCatching {
            resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun queryRelativePath(uri: Uri): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = context?.contentResolver ?: return null
        return runCatching {
            resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}

internal fun subtitleMimeType(fileName: String): String =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "json" -> "application/json"
        "vtt" -> "text/vtt"
        // Never text/plain for subtitles: MediaStore appends ".txt" to a
        // text/plain display name, producing "<episode>.srt.txt"; the exact
        // name lookup then missed it and every retry wrote another copy
        // ("<episode>.srt (1).txt"). A subtitle MIME keeps "<episode>.srt".
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "sub" -> "application/octet-stream"
        else -> "application/octet-stream"
    }
