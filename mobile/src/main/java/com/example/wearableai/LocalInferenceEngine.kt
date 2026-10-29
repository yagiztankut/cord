package com.example.wearableai

interface LocalInferenceEngine {
    suspend fun generateResponse(request: String, history: List<ChatTurn>): String

    suspend fun generateResponseStream(
        request: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String = generateResponse(request, history)
}

class OfflineFallbackEngine : LocalInferenceEngine {
    override suspend fun generateResponse(request: String, history: List<ChatTurn>): String =
        "Hata: Model seçili değil veya yüklenemedi."

    override suspend fun generateResponseStream(
        request: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String {
        return "Hata: Model seçili değil veya yüklenemedi."
    }
}
