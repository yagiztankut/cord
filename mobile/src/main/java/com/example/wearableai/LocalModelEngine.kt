package com.example.wearableai

import android.content.Context
import java.io.File

class InstalledLocalModelEngine(
    context: Context,
    modelFile: File,
    modelPreset: SupportedModel,
) : LocalInferenceEngine {

    private val llamaEngine = LlamaCppEngine(context, modelFile, modelPreset)

    override suspend fun generateResponse(request: String, history: List<ChatTurn>): String =
        llamaEngine.generateResponse(request, history)

    override suspend fun generateResponseStream(
        request: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String = llamaEngine.generateResponseStream(request, history, onChunk)
}
