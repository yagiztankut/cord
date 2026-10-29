package com.example.wearableai

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

class ModelDownloader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: ModelRepository,
    private val initializeInferenceEngine: suspend (Context, String) -> Unit,
) {
    private val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val downloadToModelId = ConcurrentHashMap<Long, String>()
    private val handledDownloads = ConcurrentHashMap.newKeySet<Long>()
    private val _downloadStates = MutableStateFlow<Map<String, ModelDownloadStatus>>(emptyMap())
    val downloadStates: StateFlow<Map<String, ModelDownloadStatus>> = _downloadStates.asStateFlow()

    init {
        scope.launch {
            runCatching {
                val initialStates = repository.getInstalledPathsSnapshot().mapValues { (id, path) ->
                    if (File(path).exists()) {
                        ModelDownloadStatus.Downloaded(id, path)
                    } else {
                        ModelDownloadStatus.NotDownloaded
                    }
                }
                _downloadStates.value = initialStates
                resumeActiveDownloads()
            }
        }
    }

    private fun resumeActiveDownloads() {
        runCatching {
            val query = DownloadManager.Query().setFilterByStatus(
                DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PENDING or DownloadManager.STATUS_PAUSED
            )
            downloadManager.query(query)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val downloadId = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                    val localUriString = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)) ?: continue
                    val fileName = localUriString.toUri().lastPathSegment
                    val model = LocalModelCatalog.supportedModels.find { it.storageFileName == fileName }
                    if (model != null) {
                        downloadToModelId[downloadId] = model.id
                        val modelsDir = File(context.filesDir, MODELS_DIR_NAME)
                        monitorDownload(downloadId, model.id, File(modelsDir, model.storageFileName))
                    }
                }
            }
        }
    }

    fun startDownload(model: SupportedModel): Long {
        val existingPath = repository.getInstalledModelPath(model.id)
        if (!existingPath.isNullOrBlank() && File(existingPath).exists()) {
            updateState(model.id, ModelDownloadStatus.Downloaded(model.id, existingPath))
            activateInstalledModel(model.id)
            return -1L
        }

        val modelsDir = File(context.filesDir, MODELS_DIR_NAME).apply { mkdirs() }
        val destinationFile = File(modelsDir, model.storageFileName)
        if (destinationFile.exists()) destinationFile.delete()

        val request = DownloadManager.Request(model.downloadUrl.toUri())
            .setTitle(model.displayName)
            .setDescription("Downloading ${model.displayName} for offline inference")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .addRequestHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Mobile Safari/537.36")
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, model.storageFileName)

        val downloadId = downloadManager.enqueue(request)
        downloadToModelId[downloadId] = model.id
        updateState(model.id, ModelDownloadStatus.Downloading(downloadId, 0, 0L, model.fileSizeBytes))
        monitorDownload(downloadId, model.id, destinationFile)
        return downloadId
    }

    fun cancelDownload(downloadId: Long) {
        downloadManager.remove(downloadId)
        jobs[downloadId]?.cancel()
        val modelId = downloadToModelId.entries.find { it.key == downloadId }?.value
        if (modelId != null) {
            downloadToModelId.remove(downloadId)
            updateState(modelId, ModelDownloadStatus.NotDownloaded)
        }
    }

    fun handleDownloadComplete(downloadId: Long) {
        var modelId = downloadToModelId[downloadId]
        var downloadedFileUri: Uri? = null
        
        val query = DownloadManager.Query().setFilterById(downloadId)
        downloadManager.query(query)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val localUriString = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                downloadedFileUri = localUriString?.toUri()
                if (modelId == null && localUriString != null) {
                    val fileName = downloadedFileUri?.lastPathSegment
                    modelId = LocalModelCatalog.supportedModels.find { it.storageFileName == fileName }?.id
                }
            }
        }

        val finalModelId = modelId ?: return
        val model = LocalModelCatalog.findById(finalModelId) ?: return
        val destinationFile = File(File(context.filesDir, MODELS_DIR_NAME), model.storageFileName)
        
        if (downloadedFileUri == null) {
            markFailed(downloadId, finalModelId, "Download URI not found")
            return
        }

        if (!handledDownloads.add(downloadId)) {
            return
        }

        scope.launch(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(downloadedFileUri!!).use { input ->
                    if (input == null) throw Exception("Failed to open downloaded file")
                    destinationFile.parentFile?.mkdirs()
                    destinationFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                downloadManager.remove(downloadId)
                
                repository.setInstalledModelPath(finalModelId, destinationFile.absolutePath)
                updateState(finalModelId, ModelDownloadStatus.Downloaded(finalModelId, destinationFile.absolutePath))
                activateInstalledModel(finalModelId)
            }.onFailure { e ->
                markFailed(downloadId, finalModelId, "Failed to save model: ${e.message}")
            }
        }
    }

    /**
     * Instantly sets the selected model active in repository and UI without blocking
     * or triggering synchronous native JNI crashes in UI thread.
     */
    fun activateInstalledModel(modelId: String) {
        val filePath = repository.getInstalledModelPath(modelId) ?: return
        val file = File(filePath)
        if (!file.exists()) {
            markFailed(null, modelId, "Installed model file is missing")
            return
        }

        repository.setSelectedModelId(modelId)
        updateState(modelId, ModelDownloadStatus.Downloaded(modelId, file.absolutePath))
        DiagnosticTracker.log("Activated identity: $modelId")
    }

    private fun monitorDownload(downloadId: Long, modelId: String, destinationFile: File) {
        jobs[downloadId]?.cancel()
        jobs[downloadId] = scope.launch(Dispatchers.IO) {
            val query = DownloadManager.Query().setFilterById(downloadId)
            while (!handledDownloads.contains(downloadId)) {
                val cursor = downloadManager.query(query)
                cursor.use {
                    if (it == null || !it.moveToFirst()) {
                        updateState(modelId, ModelDownloadStatus.Failed(downloadId, "Download record not found"))
                        return@launch
                    }

                    val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val downloaded = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val progress = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    
                    when (status) {
                        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> {
                            updateState(modelId, ModelDownloadStatus.Downloading(downloadId, 0, downloaded, if (total > 0) total else modelId.let { id -> LocalModelCatalog.findById(id)?.fileSizeBytes ?: 0L }))
                        }
                        DownloadManager.STATUS_RUNNING -> {
                            updateState(modelId, ModelDownloadStatus.Downloading(downloadId, progress, downloaded, if (total > 0) total else modelId.let { id -> LocalModelCatalog.findById(id)?.fileSizeBytes ?: 0L }))
                        }
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            if (destinationFile.exists() || downloaded > 0) {
                                handledDownloads.add(downloadId)
                                handleDownloadComplete(downloadId)
                            } else {
                                markFailed(downloadId, modelId, "Download finished but no data received")
                            }
                            return@launch
                        }
                        DownloadManager.STATUS_FAILED -> {
                            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                            markFailed(downloadId, modelId, "Download failed (code: $reason)")
                            return@launch
                        }
                    }
                }
                delay(PROGRESS_POLL_MS.milliseconds)
            }
        }
    }

    private fun markFailed(downloadId: Long?, modelId: String, message: String) {
        if (downloadId != null) {
            handledDownloads.add(downloadId)
        }
        updateState(modelId, ModelDownloadStatus.Failed(downloadId, message))
    }

    private fun updateState(modelId: String, status: ModelDownloadStatus) {
        _downloadStates.value = _downloadStates.value.toMutableMap().apply {
            put(modelId, status)
        }
    }

    companion object {
        private const val MODELS_DIR_NAME = "models"
        private const val PROGRESS_POLL_MS = 500L
    }
}
