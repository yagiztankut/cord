package com.example.wearableai

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class WearAiApplication : Application() {
    val modelRepository by lazy { ModelRepository(this) }
    
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        CrashLogger.logCrash(this, "Unhandled coroutine exception in application scope", throwable)
        DiagnosticTracker.log("Background Task Error: ${throwable.message ?: throwable.toString()}")
        Log.e("WearAiApplication", "Unhandled coroutine exception in application scope", throwable)
    }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    
    override fun onCreate() {
        super.onCreate()
        CrashLogger.init(this)
        CrashLogger.recordCheckpoint(this, "WearAiApplication onCreate completed")

        // Start Socket Server once per application lifecycle
        runCatching {
            EmulatorBridge.startServer(applicationScope) { requestText, responder ->
                applicationScope.launch(Dispatchers.IO) {
                    try {
                        CrashLogger.recordCheckpoint(this@WearAiApplication, "Socket request received: $requestText")
                        DiagnosticTracker.log(">>> Socket Received: $requestText")
                        
                        if (requestText == "PING") {
                            DiagnosticTracker.log("Ping received! Sending PONG...")
                            responder("PONG")
                            return@launch
                        }

                        conversationMemory.addUserMessage(requestText)
                        val history = conversationMemory.snapshot()
                        CrashLogger.recordCheckpoint(this@WearAiApplication, "Resolving inference engine for socket request...")
                        val response = resolveLocalInferenceEngine().generateResponseStream(
                            request = requestText,
                            history = history,
                            onChunk = { chunk ->
                                DiagnosticTracker.log(">>> Stream Chunk: ${chunk.take(15)}...")
                            }
                        )
                        
                        DiagnosticTracker.log("<<< Replying: ${response.take(15)}...")
                        conversationMemory.addAssistantMessage(response)
                        responder(response)
                    } catch (t: Throwable) {
                        CrashLogger.logCrash(this@WearAiApplication, "Socket Request Error", t)
                        DiagnosticTracker.log("Fatal Hub Error: ${t.message}")
                        responder("The Neural Hub process failed and had to restart.")
                    }
                }
            }
        }.onFailure { t ->
            CrashLogger.logCrash(this, "Server Startup Error", t)
            DiagnosticTracker.log("Server Startup Error: ${t.message}")
        }
    }

    val modelDownloader by lazy {
        ModelDownloader(
            context = this,
            scope = applicationScope,
            repository = modelRepository,
            initializeInferenceEngine = ::initializeInferenceEngine,
        )
    }
    val conversationMemory = ConversationMemory(maxTurns = 2)

    override fun onLowMemory() {
        super.onLowMemory()
        CrashLogger.recordCheckpoint(this, "System Low Memory event received")
        LlamaCppManager.unloadModel()
    }

    fun resolveLocalInferenceEngine(): LocalInferenceEngine =
        ModelRuntimeResolver(this, modelRepository).resolve()
}
