package com.example.wearableai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class LocalModelFile(
    val filename: String,
    val absolutePath: String,
    val fileSizeBytes: Long
) {
    val formattedSize: String
        get() {
            val mb = fileSizeBytes / 1000000.0
            return if (mb >= 1000) {
                "%.2f GB".format(mb / 1000.0)
            } else {
                "%.0f MB".format(mb)
            }
        }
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
