package com.example.wearableai

// Legacy file replaced by LlamaCppManager
object LiteRTModelManager {
    fun isModelLoaded(): Boolean = LlamaCppManager.isLoaded()
    fun releaseModel() { LlamaCppManager.unloadModel() }
    fun onLowMemory() { LlamaCppManager.unloadModel() }
}
