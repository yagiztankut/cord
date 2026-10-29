package com.example.wearableai

import android.content.Context
import java.io.File

class ModelRuntimeResolver(
    private val context: Context,
    private val repository: ModelRepository,
) {
    fun resolve(): LocalInferenceEngine {
        val installer = ModelInstaller(context)
        val installedFiles = installer.listModelFiles()

        var selectedPath = repository.getSelectedModelPath()
        
        // Auto-select first valid model file if none selected or if previously selected file was removed
        if (selectedPath.isNullOrBlank() || !File(selectedPath).exists()) {
            val firstValid = installedFiles.firstOrNull()
            if (firstValid != null) {
                selectedPath = firstValid.absolutePath
                repository.setSelectedModelPath(selectedPath)
            }
        }

        if (selectedPath == null || !File(selectedPath).exists()) {
            return OfflineFallbackEngine()
        }

        val modelFile = File(selectedPath)
        val matchedCatalog = LocalModelCatalog.supportedModels.firstOrNull { 
            modelFile.name.lowercase().contains(it.id.substringBefore("-")) 
        }

        val preset = matchedCatalog ?: SupportedModel(
            id = modelFile.name,
            displayName = modelFile.name,
            fileSizeBytes = modelFile.length(),
            downloadUrl = "",
            storageFileName = modelFile.name,
            description = "Local File: ${modelFile.name} (${modelFile.length() / (1024 * 1024)} MB)",
            promptTemplate = PromptTemplate(
                systemPrompt = "You are a concise voice assistant. Give 1 to 3 sentence answers.",
                userPrefix = "<|im_start|>user\n",
                assistantPrefix = "<|im_start|>assistant\n",
                stopSequences = listOf("<|im_end|>")
            ),
            notes = "Local GGUF Model File",
            targetSpecs = "ARM CPU Neon",
            requiredRamGb = 3
        )

        return LlamaCppEngine(context, modelFile, preset)
    }
}
