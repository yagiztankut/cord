package com.example.wearableai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * On-Device llama.cpp CPU Execution Engine for GGUF models.
 * Delegates directly to LlamaCppManager for native JNI libllama.so execution.
 */
class LlamaCppEngine(
    private val context: Context,
    private val modelFile: File,
    private val modelPreset: SupportedModel
) : LocalInferenceEngine {

    companion object {
        private const val TAG = "LLM"
    }

    init {
        Log.d(TAG, "LlamaCpp Engine initialized for model file: ${modelFile.name}")
        DiagnosticTracker.log("LlamaCpp GGML Engine initialized: ${modelFile.name}")
    }

    override suspend fun generateResponse(request: String, history: List<ChatTurn>): String =
        generateResponseStream(request, history, onChunk = {})

    override suspend fun generateResponseStream(
        request: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val prompt = request.trim()

        // Ensure model is loaded into LlamaCppManager memory before starting inference
        if (!LlamaCppManager.isLoaded()) {
            Log.d(TAG, "LlamaCppManager not loaded in memory. Auto-loading: ${modelFile.name}")
            DiagnosticTracker.log("LlamaCppManager not loaded in memory. Auto-loading: ${modelFile.name}")
            val loadResult = LlamaCppManager.loadModel(context, modelFile.absolutePath, modelPreset, forceBypassRamCheck = true)
            if (loadResult.isFailure) {
                val err = loadResult.exceptionOrNull()?.message ?: "Failed to load model"
                Log.e(TAG, "Auto-load Failed: $err")
                DiagnosticTracker.log("Auto-load Failed: $err")
                val msg = "Model is not loaded: $err"
                onChunk(msg)
                return@withContext msg
            }
        }

        Log.d(TAG, "Llama.cpp ARM CPU Neon Inference starting for prompt: $prompt")
        DiagnosticTracker.log("Llama.cpp ARM CPU Neon Inference: $prompt")
        CrashLogger.recordCheckpoint(context, "Llama.cpp CPU Inference starting for: $prompt")

        try {
            LlamaCppManager.generateResponseStream(context, prompt, history, onChunk)
        } catch (e: Throwable) {
            Log.e(TAG, "LlamaCppEngine execution failed: ${e.message}", e)
            DiagnosticTracker.log("LlamaCppEngine execution failed: ${e.message}")
            CrashLogger.logCrash(context, "LlamaCppEngine execution failed", e)
            val errText = "Llama.cpp Error: ${e.message}"
            onChunk(errText)
            errText
        }
    }
}
