package com.example.wearableai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Standardized byte size formatting for GGUF model files and RAM metrics.
 * Uses decimal units (1 GB = 1000 MB = 1,000,000,000 bytes) matching Hugging Face
 * and Android System File Manager.
 */
fun formatBytes(bytes: Long): String {
    val gb = bytes / 1_000_000_000.0
    val mb = bytes / 1_000_000.0
    return if (gb >= 1.0) {
        "%.2f GB".format(Locale.US, gb)
    } else {
        "%.0f MB".format(Locale.US, mb)
    }
}

data class LocalModelFile(
    val filename: String,
    val absolutePath: String,
    val fileSizeBytes: Long
) {
    val formattedSize: String
        get() = formatBytes(fileSizeBytes)
}

class ModelInstaller(private val context: Context) {
    
    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun getFileName(uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index != -1) result = cursor.getString(index)
                }
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) result = result?.substring(cut + 1)
        }
        return result ?: "model.gguf"
    }

    suspend fun importModelFile(sourceUri: Uri): LocalModelFile = withContext(Dispatchers.IO) {
        val originalName = getFileName(sourceUri)
        val sanitizedName = originalName.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        val destinationFile = File(modelsDir, sanitizedName)

        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(destinationFile).use { output ->
                input.copyTo(output)
            }
        } ?: error("Unable to read model file")

        LocalModelFile(
            filename = destinationFile.name,
            absolutePath = destinationFile.absolutePath,
            fileSizeBytes = destinationFile.length()
        )
    }

    fun listModelFiles(): List<LocalModelFile> {
        val files = modelsDir.listFiles()?.filter { 
            it.isFile && (it.extension.lowercase() == "gguf" || 
                         it.extension.lowercase() == "bin" || 
                         it.extension.lowercase() == "task" || 
                         it.extension.lowercase() == "litertlm" || 
                         it.extension.lowercase() == "model") 
        } ?: emptyList()

        return files.map { file ->
            LocalModelFile(
                filename = file.name,
                absolutePath = file.absolutePath,
                fileSizeBytes = file.length()
            )
        }.distinctBy { it.absolutePath }
    }

    fun deleteModelFile(filename: String): Boolean {
        val file = File(modelsDir, filename)
        return file.delete()
    }

    fun deleteAllModels() {
        modelsDir.listFiles()?.forEach { it.delete() }
    }
}

data class InstalledModel(
    val modelId: String,
    val absolutePath: String,
    val fileSizeBytes: Long,
)
