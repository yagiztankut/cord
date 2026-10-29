package com.example.wearableai

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

fun interface LlamaStreamCallback {
    fun onChunk(chunk: String)
}

enum class ModelState {
    UNLOADED,
    LOADING,
    LOADED,
    ERROR
}

/**
 * Singleton Llama.cpp C++ Model Manager (JNI libllama_jni.so).
 * Loads and keeps a single GGUF model instance in memory.
 */
object LlamaCppManager {
    private const val TAG = "LLM"
    private const val LOAD_TAG = "ModelLoad"
    
    private val activeModelPtr = AtomicLong(0L)
    @Volatile
    private var activeModelPath: String? = null
    @Volatile
    private var activeModelPreset: SupportedModel? = null

    private val _modelState = MutableStateFlow(ModelState.UNLOADED)
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val modelMutex = Mutex()

    // Default configurable parameters
    var contextSize: Int = 2048
    var maxTokens: Int = 150
    var temperature: Float = 0.3f
    var topP: Float = 0.9f
    var repeatPenalty: Float = 1.1f
    var threadCount: Int = 4
    var userSystemPrompt: String = ""

    private var wakeLock: PowerManager.WakeLock? = null

    init {
        runCatching {
            try {
                System.loadLibrary("llama_jni")
            } catch (_: UnsatisfiedLinkError) {
                System.loadLibrary("llama")
            }
            Log.d(TAG, "SUCCESS: Native libllama_jni.so C++ library loaded")
            DiagnosticTracker.log("SUCCESS: Native libllama_jni.so C++ library loaded")
        }.onFailure { e ->
            Log.e(TAG, "FATAL: Native library load failed: ${e.message}", e)
            DiagnosticTracker.log("FATAL: Native library load failed: ${e.message}")
        }
    }

    private external fun nativeInitModel(modelPath: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeGetModelName(modelPtr: Long): String
    private external fun nativeGetChatTemplate(modelPtr: Long): String
    private external fun nativeApplyChatTemplate(
        modelPtr: Long,
        roles: Array<String>,
        contents: Array<String>,
        addAss: Boolean
    ): String
    private external fun nativeCancelInference()
    private external fun nativeGenerateStream(
        modelPtr: Long,
        prompt: String,
        temp: Float,
        topP: Float,
        repeatPenalty: Float,
        maxTokens: Int,
        callback: LlamaStreamCallback
    ): Boolean
    private external fun nativeFreeModel(modelPtr: Long)

    /**
     * Correct pointer validity check:
     * Pointer can be negative in signed 64-bit Long representation on ARM64 when bit 63 is set.
     * Therefore, check MUST be `ptr != 0L` instead of `ptr > 0L`.
     */
    fun isLoaded(): Boolean = activeModelPtr.get() != 0L

    fun getLoadedModelPath(): String? = activeModelPath

    fun cancelInference() {
        runCatching { nativeCancelInference() }
    }

    private fun setModelState(newState: ModelState) {
        val oldState = _modelState.value
        if (oldState != newState) {
            _modelState.value = newState
            Log.i(TAG, "ModelState changed: $oldState -> $newState")
            DiagnosticTracker.log("ModelState: $oldState -> $newState")
        }
    }

    private fun logDiagnosticInfo(tag: String, stage: String) {
        val ptr = activeModelPtr.get()
        val ptrHex = "0x" + java.lang.Long.toHexString(ptr)
        val identityHash = System.identityHashCode(this)
        val threadName = Thread.currentThread().name
        val pid = Process.myPid()
        val loaded = isLoaded()
        val state = _modelState.value

        Log.i(tag, "DIAGNOSTIC [$stage]: hash=$identityHash | ptr=$ptrHex ($ptr) | isLoaded=$loaded | state=$state | thread=$threadName | pid=$pid")
        DiagnosticTracker.log("DIAGNOSTIC [$stage]: hash=$identityHash, ptr=$ptrHex, loaded=$loaded, state=$state, thread=$threadName, pid=$pid")
    }

    suspend fun loadModel(
        context: Context,
        modelPath: String,
        preset: SupportedModel,
        forceBypassRamCheck: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        modelMutex.withLock {
            setModelState(ModelState.LOADING)
            logDiagnosticInfo(LOAD_TAG, "loadModel_start")

            val file = File(modelPath)
            if (!file.exists() || file.length() <= 0) {
                val err = "GGUF model file not found or empty at: $modelPath"
                Log.e(TAG, "Load Error: $err")
                setModelState(ModelState.ERROR)
                return@withContext Result.failure(IllegalArgumentException(err))
            }

            if (!verifyGgufHeader(file)) {
                val err = "Selected file is not a valid GGUF model (Missing 'GGUF' 4-byte header)"
                Log.e(TAG, "Load Refused: $err")
                DiagnosticTracker.log("Load Refused: $err")
                setModelState(ModelState.ERROR)
                return@withContext Result.failure(IllegalArgumentException(err))
            }

            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memoryInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)
            val freeRamBytes = memoryInfo.availMem
            val requiredRamBytes = (file.length() * 1.3).toLong()

            if (!forceBypassRamCheck && requiredRamBytes > freeRamBytes) {
                val freeMb = freeRamBytes / 1048576L
                val reqMb = requiredRamBytes / 1048576L
                val warn = "RAM Warning: Model requires ~${reqMb}MB RAM, but device has ${freeMb}MB free."
                Log.w(TAG, warn)
                DiagnosticTracker.log(warn)
                setModelState(ModelState.ERROR)
                return@withContext Result.failure(IllegalStateException("RAM_WARNING: $warn"))
            }

            // Unload old model via nativeFreeModel before loading new model
            unloadModelInternal()
            System.gc()
            delay(200.milliseconds)

            Log.d(TAG, "llama.cpp C++ loading ${file.name} (${file.length() / 1048576L}MB)...")
            DiagnosticTracker.log("llama.cpp C++ loading ${file.name} (${file.length() / 1048576L}MB)...")

            val ptr = nativeInitModel(file.absolutePath, contextSize, threadCount)
            if (ptr == -1L) {
                val err = "File header is not a valid GGUF structure (code -1)"
                Log.e(TAG, "Load Error: $err")
                setModelState(ModelState.ERROR)
                return@withContext Result.failure(IllegalArgumentException(err))
            }
            if (ptr == 0L) {
                val err = "llama.cpp nativeInitModel failed to allocate model context (handle 0 - OOM veya desteklenmeyen format)"
                Log.e(TAG, "Load Error: $err")
                setModelState(ModelState.ERROR)
                return@withContext Result.failure(IllegalStateException(err))
            }

            activeModelPtr.set(ptr)
            activeModelPath = file.absolutePath
            activeModelPreset = preset
            setModelState(ModelState.LOADED)

            logDiagnosticInfo(LOAD_TAG, "loadModel_success")

            val rawMetaName = nativeGetModelName(ptr)
            val fileMb = file.length() / 1048576L

            val toastMessage: String
            if (rawMetaName.isNotBlank()) {
                toastMessage = "Model: $rawMetaName (${fileMb}MB)"
                Log.i(LOAD_TAG, "Model Loaded -> Path: ${file.absolutePath} | general.name: '$rawMetaName' | Size: ${fileMb}MB")
            } else {
                toastMessage = "Model (Filename): ${file.name} (${fileMb}MB)"
                Log.i(LOAD_TAG, "Model Loaded -> Path: ${file.absolutePath} | general.name: (none, using filename) | Size: ${fileMb}MB")
            }

            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, toastMessage, Toast.LENGTH_LONG).show()
            }

            val chatTemplate = nativeGetChatTemplate(ptr)
            if (chatTemplate.isBlank()) {
                Log.w(TAG, "Notice: GGUF metadata does not contain tokenizer.chat_template")
                DiagnosticTracker.log("Notice: GGUF metadata does not contain tokenizer.chat_template.")
            } else {
                Log.d(TAG, "GGUF Chat Template loaded from metadata: ${chatTemplate.take(100)}...")
                DiagnosticTracker.log("GGUF Chat Template loaded from metadata.")
            }

            Log.d(TAG, "SUCCESS: llama.cpp model active: ${file.name}")
            DiagnosticTracker.log("SUCCESS: llama.cpp model active: ${file.name}")
            Result.success(Unit)
        }
    }

    suspend fun generateResponseStream(
        context: Context,
        prompt: String,
        history: List<ChatTurn>,
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        modelMutex.withLock {
            logDiagnosticInfo(TAG, "generateStream_start")

            val ptr = activeModelPtr.get()
            if (ptr == 0L) {
                val err = "Model is not loaded (ptr == 0L)"
                Log.e(TAG, "Inference Error: $err")
                DiagnosticTracker.log("Inference Error: $err")
                onChunk("Error: Model is not loaded")
                return@withContext "Error: Model is not loaded"
            }

            val preset = activeModelPreset ?: LocalModelCatalog.supportedModels.first()

            PerformanceBenchmarkTracker.startInferenceSession(context, preset.id)
            NeuralProcessService.start(context)
            acquireWakeLock(context)

            val fullResponseBuilder = StringBuilder()

            try {
                val pStart = System.currentTimeMillis()
                val formattedPrompt = buildPromptString(ptr, prompt, history, preset)
                val pEnd = System.currentTimeMillis()
                Log.i("PERF", "[2b/5] PROMPT_FORMATTED: Prompt formatted (${formattedPrompt.length} chars) in ${pEnd - pStart} ms")
                DiagnosticTracker.log("llama.cpp C++ executing prompt (${formattedPrompt.length} chars)...")
                CrashLogger.recordCheckpoint(context, "llama.cpp JNI executing prompt: ${prompt.take(30)}")

                var isFirstChunk = true

                val success = nativeGenerateStream(
                    ptr,
                    formattedPrompt,
                    temperature,
                    topP,
                    repeatPenalty,
                    maxTokens,
                    { chunk ->
                        if (chunk.isNotEmpty()) {
                            if (isFirstChunk) {
                                PerformanceBenchmarkTracker.recordFirstChunk()
                                isFirstChunk = false
                            }
                            fullResponseBuilder.append(chunk)
                            PerformanceBenchmarkTracker.recordChunk(chunk)
                            onChunk(chunk)
                        }
                    }
                )

                val finalResult = fullResponseBuilder.toString().trim()
                if (finalResult.isBlank()) {
                    val ptrHex = "0x" + java.lang.Long.toHexString(ptr)
                    val techError = "Empty output: Native layer completed but returned no tokens (Handle: $ptrHex, Status: $success)"
                    Log.w(TAG, techError)
                    DiagnosticTracker.log(techError)
                    onChunk("Model returned empty response.")
                    return@withContext "Model returned empty response."
                }

                PerformanceBenchmarkTracker.finishInferenceSession(context, finalResult.length)
                CrashLogger.recordCheckpoint(context, "llama.cpp JNI completed (${finalResult.length} chars)")
                finalResult
            } catch (e: Throwable) {
                Log.e(TAG, "llama.cpp Inference Error: ${e.message}", e)
                DiagnosticTracker.log("llama.cpp Inference Error: ${e.message}")
                CrashLogger.logCrash(context, "llama.cpp Inference Error", e)
                val errText = "llama_decode error code: ${e.message}"
                onChunk(errText)
                errText
            } finally {
                releaseWakeLock()
                NeuralProcessService.stop(context)
            }
        }
    }

    fun unloadModel() {
        runBlocking(Dispatchers.IO) {
            modelMutex.withLock {
                unloadModelInternal()
            }
        }
    }

    private fun unloadModelInternal() {
        val ptr = activeModelPtr.getAndSet(0L)
        if (ptr != 0L) {
            runCatching { nativeFreeModel(ptr) }
        }
        activeModelPath = null
        activeModelPreset = null
        setModelState(ModelState.UNLOADED)
        System.gc()
    }

    private fun verifyGgufHeader(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { input ->
                val header = ByteArray(4)
                if (input.read(header) < 4) return false
                header[0] == 'G'.code.toByte() && header[1] == 'G'.code.toByte() && header[2] == 'U'.code.toByte() && header[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }

    private fun buildPromptString(
        ptr: Long,
        userPrompt: String,
        history: List<ChatTurn>,
        preset: SupportedModel
    ): String {
        val systemMsg = if (userSystemPrompt.isNotBlank()) {
            userSystemPrompt.trim()
        } else {
            preset.promptTemplate.systemPrompt.trim()
        }

        val roles = mutableListOf<String>()
        val contents = mutableListOf<String>()

        if (systemMsg.isNotBlank()) {
            roles.add("system")
            contents.add(systemMsg)
        }

        history.takeLast(2).forEach { turn ->
            when (turn.role) {
                ChatTurn.Role.User -> {
                    roles.add("user")
                    contents.add(turn.content.trim())
                }
                ChatTurn.Role.Assistant -> {
                    roles.add("assistant")
                    contents.add(turn.content.trim())
                }
            }
        }

        roles.add("user")
        contents.add(userPrompt.trim())

        if (ptr != 0L) {
            val templated = runCatching {
                nativeApplyChatTemplate(ptr, roles.toTypedArray(), contents.toTypedArray(), true)
            }.getOrDefault("")

            if (templated.isNotBlank()) {
                Log.d(TAG, "Applied GGUF chat template successfully (${templated.length} chars)")
                return templated
            }
        }

        Log.w(TAG, "Chat template from GGUF metadata unavailable or failed; using safe fallback format")
        return buildString {
            if (systemMsg.isNotBlank()) {
                append("<|im_start|>system\n").append(systemMsg).append("<|im_end|>\n")
            }
            history.takeLast(2).forEach { turn ->
                when (turn.role) {
                    ChatTurn.Role.User -> append("<|im_start|>user\n").append(turn.content.trim()).append("<|im_end|>\n")
                    ChatTurn.Role.Assistant -> append("<|im_start|>assistant\n").append(turn.content.trim()).append("<|im_end|>\n")
                }
            }
            append("<|im_start|>user\n").append(userPrompt.trim()).append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
    }

    private fun acquireWakeLock(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WearableAi:LlamaLock").apply {
                acquire(45000L)
            }
        } catch (_: Exception) { }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) { }
        wakeLock = null
    }
}
