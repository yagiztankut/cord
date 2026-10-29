package com.example.wearableai

import android.content.Context

suspend fun initializeInferenceEngine(context: Context, modelPath: String) {
    if (modelPath.isBlank()) {
        error("Model path cannot be blank")
    }
    val preset = LocalModelCatalog.supportedModels.first()
    LlamaCppManager.loadModel(context, modelPath, preset)
}
