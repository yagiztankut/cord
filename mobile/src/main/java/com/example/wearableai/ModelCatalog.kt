package com.example.wearableai

data class PromptTemplate(
    val systemPrompt: String,
    val userPrefix: String,
    val assistantPrefix: String,
    val stopSequences: List<String> = emptyList(),
) {
    fun format(history: List<ChatTurn>, userMessage: String): String = buildString {
        if (systemPrompt.isNotBlank()) {
            append(systemPrompt.trim())
            append("\n\n")
        }

        history.forEach { turn ->
            when (turn.role) {
                ChatTurn.Role.User -> append(userPrefix)
                ChatTurn.Role.Assistant -> append(assistantPrefix)
            }
            append(turn.content.trim())
            append('\n')
        }

        append(userPrefix)
        append(userMessage.trim())
        append('\n')
        append(assistantPrefix)
    }
}

data class SupportedModel(
    val id: String,
    val displayName: String,
    val fileSizeBytes: Long,
    val downloadUrl: String,
    val storageFileName: String,
    val description: String,
    val promptTemplate: PromptTemplate,
    val notes: String,
    val targetSpecs: String,
    val requiredRamGb: Int
) {
    val localAbsolutePathHint: String
        get() = storageFileName

    fun getSuitability(context: android.content.Context): Suitability {
        val activityManager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        val totalRamGb = memoryInfo.totalMem / 1073741824L

        return when {
            totalRamGb >= (requiredRamGb + 2) -> Suitability.OPTIMAL
            totalRamGb >= requiredRamGb -> Suitability.STABLE
            totalRamGb >= (requiredRamGb - 2) -> Suitability.RISKY
            else -> Suitability.UNSUPPORTED
        }
    }
}

enum class Suitability(val label: String, val color: Long) {
    OPTIMAL("Highly Likely", 0xFF03DAC5),
    STABLE("Likely", 0xFFBB86FC),
    RISKY("Risky / Slow", 0xFFFBBC05),
    UNSUPPORTED("Unsupported", 0xFFCF6679)
}

object LocalModelCatalog {
    val supportedModels: List<SupportedModel> = listOf(
        SupportedModel(
            id = "qwen2.5-0.5b-gguf",
            displayName = "Qwen 2.5 0.5B GGUF (Recommended)",
            fileSizeBytes = 390_000_000L,
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            storageFileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            description = "High-speed 390MB GGUF model running on CPU ARM Neon threads.",
            promptTemplate = PromptTemplate(
                systemPrompt = "You are a concise voice assistant. Give 1 to 3 sentence answers.",
                userPrefix = "<|im_start|>user\n",
                assistantPrefix = "<|im_start|>assistant\n",
                stopSequences = listOf("<|im_end|>"),
            ),
            notes = "Standard GGUF format for llama.cpp CPU execution.",
            targetSpecs = "3GB+ RAM / ARM CPU Neon",
            requiredRamGb = 3
        ),
        SupportedModel(
            id = "smollm2-1.3b-gguf",
            displayName = "SmolLM2 1.3B GGUF",
            fileSizeBytes = 800_000_000L,
            downloadUrl = "https://huggingface.co/HuggingFaceTB/SmolLM2-1.3B-Instruct-GGUF/resolve/main/smollm2-1.3b-instruct-q4_k_m.gguf",
            storageFileName = "smollm2-1.3b-instruct-q4_k_m.gguf",
            description = "Hugging Face's open 1.3B GGUF model.",
            promptTemplate = PromptTemplate(
                systemPrompt = "You are a concise voice assistant. Give 1 to 3 sentence answers.",
                userPrefix = "<|im_start|>user\n",
                assistantPrefix = "<|im_start|>assistant\n",
                stopSequences = listOf("<|im_end|>"),
            ),
            notes = "Great reasoning and fast CPU performance.",
            targetSpecs = "4GB+ RAM / ARM CPU Neon",
            requiredRamGb = 4
        ),
        SupportedModel(
            id = "llama3.2-1b-gguf",
            displayName = "Llama 3.2 1B GGUF",
            fileSizeBytes = 700_000_000L,
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            storageFileName = "llama-3.2-1b-instruct-q4_k_m.gguf",
            description = "Meta's ultralight 1B GGUF model for ARM CPU Neon.",
            promptTemplate = PromptTemplate(
                systemPrompt = "You are a concise voice assistant. Give 1 to 3 sentence answers.",
                userPrefix = "<|begin_of_text|><|start_header_id|>user<|end_header_id|>\n\n",
                assistantPrefix = "<|eot_id|><|start_header_id|>assistant<|end_header_id|>\n\n",
                stopSequences = listOf("<|eot_id|>"),
            ),
            notes = "Open access GGUF format.",
            targetSpecs = "4GB+ RAM / ARM CPU Neon",
            requiredRamGb = 4
        )
    )

    fun findById(id: String): SupportedModel? {
        return supportedModels.firstOrNull { it.id == id }
            ?: supportedModels.firstOrNull { id.contains(it.id.substringBefore("-")) }
            ?: supportedModels.firstOrNull()
    }
}
