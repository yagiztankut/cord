package com.example.wearableai

import android.content.Context
import java.io.File

// Legacy class redirected to LlamaCppEngine
class MediaPipeInferenceEngine(
    context: Context,
    modelPath: String,
    modelPreset: SupportedModel
) : LocalInferenceEngine {

    private val llamaEngine = LlamaCppEngine(context, File(modelPath), modelPreset)

    override suspend fun generateResponse(request: String, history: List<ChatTurn>): String =
        llamaEngine.generateResponse(request, history)

    override suspend fun generateResponseStream(
        request: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String = llamaEngine.generateResponseStream(request, history, onChunk)
}
