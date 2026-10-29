package com.example.wearableai

sealed interface ModelDownloadStatus {
    data object NotDownloaded : ModelDownloadStatus

    data class Downloading(
        val downloadId: Long,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : ModelDownloadStatus

    data class Downloaded(
        val modelId: String,
        val filePath: String,
    ) : ModelDownloadStatus

    data class Failed(
        val downloadId: Long?,
        val message: String,
    ) : ModelDownloadStatus
}

