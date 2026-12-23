package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import android.net.Uri
import android.provider.DocumentsContract
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool

internal class AndroidDownloadScheduler(val context: Context) {
    init {
        DownloadsPlatformDownloader.noteContext(context)
    }

    val store = AndroidDownloadStore(File(context.filesDir, "download-transfers"))
    val directory = File(context.filesDir, "downloads")
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun enqueue(item: DownloadItem): AndroidDownloadTransfer {
        val previous = store.get(item.fileName)
        val transfer = store.begin(item)
        val existing = previous?.generation == transfer.generation
        if (existing && Build.VERSION.SDK_INT >= 34) return transfer
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                check(jobScheduler().schedule(buildJob(transfer)) == JobScheduler.RESULT_SUCCESS) {
                    "Android could not start the download. Open the app and try again."
                }
            } else {
                val work = OneTimeWorkRequestBuilder<DownloadsTransferWorker>()
                    .setInputData(workDataOf(FILE_NAME to item.fileName, GENERATION to transfer.generation))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(transfer), if (existing) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, work,
                )
                operation.result.addListener({
                    try {
                        operation.result.get()
                    } catch (error: Exception) {
                        fail(transfer, error)
                        notifyCurrent(item.fileName)
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (error: Exception) {
            fail(transfer, error)
        }
        return store.get(item.fileName) ?: transfer
    }

    @RequiresApi(34)
    internal fun buildJob(transfer: AndroidDownloadTransfer): JobInfo =
        JobInfo.Builder(transfer.jobId, ComponentName(context, DownloadsTransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setEstimatedNetworkBytes(transfer.item.totalBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), 0L)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setExtras(PersistableBundle().apply {
                putString(FILE_NAME, transfer.item.fileName)
                putString(GENERATION, transfer.generation)
            })
            .build()

    @RequiresApi(34)
    private fun jobScheduler(): JobScheduler =
        context.getSystemService(JobScheduler::class.java).forNamespace(JOB_NAMESPACE)

    fun restore(item: DownloadItem): DownloadItem {
        var transfer = store.get(item.fileName)?.takeIf { it.item.id == item.id }
            ?: return if (item.status == DownloadStatus.Downloading) {
                item.copy(status = DownloadStatus.Paused, errorMessage = null)
            } else item
        if (transfer.item.status == DownloadStatus.Downloading && Build.VERSION.SDK_INT >= 34 &&
            jobScheduler().getPendingJob(transfer.jobId) == null) {
            pause(item.fileName)
            transfer = store.get(item.fileName) ?: transfer
        }
        return transfer.item
    }

    fun pause(fileName: String) {
        val transfer = store.get(fileName) ?: return
        if (transfer.item.status != DownloadStatus.Downloading) return
        val paused = store.update(fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null))
        }
        cancelScheduled(transfer)
        paused?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    fun remove(fileName: String) {
        val transfer = store.get(fileName)
        store.remove(fileName)
        transfer?.let(::cancelScheduled)
        transfer?.let { DownloadsLiveStatusPlatform.removeNotification(it.item.id) }
        cleanupScope.launch {
            lock(fileName).withLock {
                if (store.get(fileName) == null) {
                    File(directory, "$fileName.part").delete()
                    DownloadSubtitleStorage(File(directory, fileName).toURI().toString()).remove()
                }
            }
        }
    }

    private fun cancelScheduled(transfer: AndroidDownloadTransfer) {
        if (Build.VERSION.SDK_INT >= 34) jobScheduler().cancel(transfer.jobId)
        else WorkManager.getInstance(context).cancelUniqueWork(workName(transfer))
    }

    suspend fun execute(
        transfer: AndroidDownloadTransfer,
        network: Network? = null,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = lock(transfer.item.fileName).withLock {
        val fileName = transfer.item.fileName
        if (!isActive(transfer)) return@withLock false
        val destination = File(directory, fileName)
        destination.parentFile?.mkdirs()
        val client = if (network != null) {
            downloadHttpClient.newBuilder()
                .socketFactory(network.socketFactory)
                .dns { network.getAllByName(it).toList() }
                .connectionPool(ConnectionPool())
                .build()
        } else downloadHttpClient
        try {
            DownloadSubtitles.prepare(transfer.item, destination.toURI().toString())
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            var lastProgressAt = 0L
            val onHeaders = { total: Long?, validator: String? ->
                updateActive(transfer) { it.copy(validator = validator, item = it.item.copy(totalBytes = total)) }
                Unit
            }
            val onTransferProgress = { bytes: Long, total: Long? ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressAt >= 1_000L || bytes == total) {
                    lastProgressAt = now
                    updateActive(transfer) {
                        it.copy(item = it.item.copy(downloadedBytes = bytes, totalBytes = total))
                    }?.let(onProgress)
                }
            }
            val torrentSource = transfer.item.torrentSource
            val partial = when {
                destination.isFile -> destination
                torrentSource != null -> transferTorrentDownload(
                    context = context,
                    item = transfer.item,
                    source = torrentSource,
                    directory = directory,
                    onHeaders = onHeaders,
                    onProgress = onTransferProgress,
                )
                else -> transferAndroidDownload(
                    item = transfer.item,
                    directory = directory,
                    validator = transfer.validator,
                    client = client,
                    onHeaders = onHeaders,
                    onProgress = onTransferProgress,
                )
            }
            currentCoroutineContext().ensureActive()
            if (partial != destination && !partial.renameTo(destination)) {
                throw IOException("Could not finalize the downloaded file")
            }
            val bytes = destination.length()
            // Chosen location: the user-picked external folder when set
            // (failure marks it unavailable and fails the download so the
            // user can pick another), otherwise the default public
            // Download/Nuvio folder, auto-created with the series/movie
            // subfolder. Video and its same-basename subtitles move
            // together; if the public folder is unavailable the completed
            // download stays in internal storage instead of failing.
            val externalFolderUri = DownloadsExternalFolderPlatform.selectedFolderUri()
            val completedUri = if (!externalFolderUri.isNullOrBlank()) {
                val externalUri = copyDownloadToExternalFolder(
                    context = context,
                    treeUri = Uri.parse(externalFolderUri),
                    source = destination,
                    fileName = fileName,
                )
                deleteInternalDownloadFiles(destination)
                externalUri
            } else {
                copyDownloadToDefaultDownloads(context, destination, fileName)
                    ?.also { deleteInternalDownloadFiles(destination) }
                    ?: destination.toURI().toString()
            }
            updateActive(transfer) { current ->
                current.copy(item = current.item.copy(
                    status = DownloadStatus.Completed,
                    localFileUri = completedUri,
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    errorMessage = null,
                ))
            }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            val retry = shouldRetryAndroidDownload(error, transfer.retryCount)
            if (retry) updateActive(transfer) { it.copy(retryCount = it.retryCount + 1) }
            else fail(transfer, error)
            retry
        } finally {
            if (network != null) withContext(NonCancellable + Dispatchers.IO) { client.connectionPool.evictAll() }
        }
    }

    fun isActive(transfer: AndroidDownloadTransfer): Boolean = store.get(transfer.item.fileName)?.let {
        it.generation == transfer.generation && it.item.status == DownloadStatus.Downloading
    } == true

    fun fail(transfer: AndroidDownloadTransfer, error: Exception) {
        updateActive(transfer) {
            it.copy(item = it.item.copy(
                status = DownloadStatus.Failed,
                errorMessage = arabicDownloadError(error),
            ))
        }
    }

    // User-facing Arabic reason; never a raw system exception string.
    private fun arabicDownloadError(error: Exception): String {
        val raw = error.message.orEmpty()
        return when {
            raw.contains("startForegroundService", true) ->
                "النظام منع بدء التحميل بالخلفية — افتح التطبيق وسيستأنف تلقائياً."
            raw.contains("Unable to resolve host", true) ||
                raw.contains("Failed to connect", true) ||
                raw.contains("timeout", true) ->
                "تعذّر الاتصال بمصدر التحميل — تأكد من الإنترنت وجرّب الاستئناف."
            raw.contains("HTTP 403") || raw.contains("HTTP 401") ->
                "المصدر رفض التحميل (رابط منتهي أو محمي) — جرّب مصدراً آخر."
            raw.contains("HTTP 404") || raw.contains("HTTP 410") ->
                "رابط التحميل غير موجود/منتهي — جرّب مصدراً آخر."
            raw.contains("HTTP 5") -> "خادم المصدر بيه خلل مؤقت — جرّب الاستئناف بعد شوية."
            raw.isNotBlank() && raw.any { it in '\u0600'..'\u06FF' } -> raw
            else -> "فشل التحميل — جرّب الاستئناف أو مصدراً آخر."
        }
    }

    fun notifyCurrent(fileName: String) {
        store.get(fileName)?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    private fun updateActive(
        transfer: AndroidDownloadTransfer,
        update: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = store.update(transfer.item.fileName, transfer.generation) {
        if (it.item.status == DownloadStatus.Downloading) {
            update(it).let { changed -> changed.copy(item = changed.item.copy(updatedAtEpochMs = System.currentTimeMillis())) }
        } else it
    }

    private fun lock(fileName: String): Mutex = locks.getOrPut(fileName) { Mutex() }
    private fun workName(transfer: AndroidDownloadTransfer) = "nuvio-download-${transfer.jobId}"

    companion object {
        const val FILE_NAME = "download_file_name"
        const val GENERATION = "download_generation"
        const val JOB_NAMESPACE = "nuvio-downloads"
    }
}

internal fun shouldRetryAndroidDownload(error: Exception, retries: Int): Boolean =
    retries < 4 && error !is ExternalFolderDownloadException && when (error) {
        is DownloadHttpException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
        is IOException -> true
        else -> false
    }

/** Subtitle + manifest files sitting beside [video] with its basename. */
internal fun downloadSiblingFiles(video: File): List<File> {
    val baseName = video.name.substringBeforeLast('.')
    return video.parentFile?.listFiles()
        ?.filter { file ->
            file.isFile && file.name != video.name && file.name.startsWith("$baseName.")
        }
        .orEmpty()
}

internal fun deleteInternalDownloadFiles(video: File) {
    downloadSiblingFiles(video).forEach { it.delete() }
    video.delete()
    // Legacy subtitle folder, if any.
    File(video.path + ".subtitles").deleteRecursively()
}

/**
 * Copies the video and its same-basename subtitles into
 * `<chosen folder>/<Series or Movie folder>/`, creating the subfolder when
 * missing and reusing it for later episodes.
 */
internal fun copyDownloadToExternalFolder(
    context: Context,
    treeUri: Uri,
    source: File,
    fileName: String,
): String {
    return try {
        val resolver = context.contentResolver
        val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        var parentDocumentId = treeDocumentId
        val folderName = fileName.substringBeforeLast('/', "")
        if (folderName.isNotBlank()) {
            parentDocumentId = findOrCreateChildFolder(
                context = context,
                treeUri = treeUri,
                parentDocumentId = treeDocumentId,
                folderName = folderName,
            )
        }
        val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            parentDocumentId,
        )
        fun copyOne(file: File, name: String, mimeType: String): Uri {
            val documentUri = DocumentsContract.createDocument(
                resolver,
                parentDocumentUri,
                mimeType,
                name,
            ) ?: throw IllegalStateException("Could not create the download file.")
            try {
                val copiedBytes = file.inputStream().use { input ->
                    resolver.openOutputStream(documentUri, "w")?.use { output ->
                        input.copyTo(output)
                    } ?: throw IllegalStateException("Could not open the download file.")
                }
                val externalSize = resolver.openAssetFileDescriptor(documentUri, "r")?.use {
                    descriptor -> descriptor.length.takeIf { it >= 0L }
                }
                if (copiedBytes != file.length() ||
                    (externalSize != null && externalSize != file.length())
                ) {
                    throw EOFException(
                        "External copy interrupted at ${externalSize ?: copiedBytes} / ${file.length()} bytes",
                    )
                }
            } catch (error: Throwable) {
                runCatching { DocumentsContract.deleteDocument(resolver, documentUri) }
                    .getOrElse { resolver.delete(documentUri, null, null) }
                throw error
            }
            return documentUri
        }
        val videoUri = copyOne(source, source.name, source.name.downloadMimeType())
        downloadSiblingFiles(source).forEach { sibling ->
            copyOne(sibling, sibling.name, subtitleMimeType(sibling.name))
        }
        videoUri.toString()
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        DownloadsExternalFolderPlatform.markUnavailable()
        throw ExternalFolderDownloadException()
    }
}

private fun findOrCreateChildFolder(
    context: Context,
    treeUri: Uri,
    parentDocumentId: String,
    folderName: String,
): String {
    val resolver = context.contentResolver
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
    resolver.query(
        childrenUri,
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        ),
        null,
        null,
        null,
    )?.use { cursor ->
        val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (cursor.moveToNext()) {
            if (cursor.getString(nameIndex) == folderName &&
                cursor.getString(mimeIndex) == DocumentsContract.Document.MIME_TYPE_DIR
            ) {
                return cursor.getString(idIndex)
            }
        }
    }
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocumentId)
    val created = DocumentsContract.createDocument(
        resolver,
        parentUri,
        DocumentsContract.Document.MIME_TYPE_DIR,
        folderName,
    ) ?: throw IllegalStateException("Could not create the download folder.")
    return DocumentsContract.getDocumentId(created)
}

/**
 * Default location: public `Download/Nuvio/<Series or Movie folder>/`,
 * auto-created via MediaStore. Returns null when unavailable (old Android
 * or provider failure) so the download stays in internal storage.
 */
internal fun copyDownloadToDefaultDownloads(
    context: Context,
    source: File,
    fileName: String,
): String? {
    if (Build.VERSION.SDK_INT < 29) return null
    return runCatching {
        val resolver = context.contentResolver
        val folderName = fileName.substringBeforeLast('/', "")
        val relativePath = if (folderName.isBlank()) {
            "Download/Nuvio/"
        } else {
            "Download/Nuvio/$folderName/"
        }
        val collection = android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY,
        )
        fun copyOne(file: File, mimeType: String): Uri {
            val uri = resolver.insert(
                collection,
                android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                },
            ) ?: throw IllegalStateException("Could not create the download file.")
            try {
                file.inputStream().use { input ->
                    resolver.openOutputStream(uri, "w")?.use { output -> input.copyTo(output) }
                        ?: throw IllegalStateException("Could not open the download file.")
                }
                resolver.update(
                    uri,
                    android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    },
                    null,
                    null,
                )
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
            return uri
        }
        val videoUri = copyOne(source, source.name.downloadMimeType())
        downloadSiblingFiles(source).forEach { sibling ->
            copyOne(sibling, subtitleMimeType(sibling.name))
        }
        videoUri.toString()
    }.getOrNull()
}

internal class ExternalFolderDownloadException : IOException(
    "The external download folder is unavailable. Choose another folder in Enhanced settings.",
)

private fun String.downloadMimeType(): String {
    val normalized = substringBefore('?').substringBefore('#').lowercase()
    return when {
        normalized.endsWith(".mkv") -> "video/x-matroska"
        normalized.endsWith(".webm") -> "video/webm"
        normalized.endsWith(".avi") -> "video/x-msvideo"
        normalized.endsWith(".mov") -> "video/quicktime"
        normalized.endsWith(".ts") -> "video/mp2t"
        else -> "video/mp4"
    }
}
