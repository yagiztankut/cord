package com.example.wearableai

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.UUID

class AiRequestListenerService : WearableListenerService() {
    
    companion object {
        private const val SAVE_TAG = "SaveMsg"
    }

    override fun onCreate() {
        super.onCreate()
        CrashLogger.recordCheckpoint(this, "AiRequestListenerService created")
        DiagnosticTracker.log("Service created and listening...")
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val rxTime = System.currentTimeMillis()
        Log.i("PERF", "[1/5] WATCH_RX: Message received from watch: path=${messageEvent.path}, nodeId=${messageEvent.sourceNodeId}, bytes=${messageEvent.data.size}")
        CrashLogger.recordCheckpoint(this, "DataLayer packet from: ${messageEvent.sourceNodeId.take(5)} Path: ${messageEvent.path}")
        DiagnosticTracker.log("WATCH_RX: Packet from: ${messageEvent.sourceNodeId.take(5)} Path: ${messageEvent.path}")

        when (messageEvent.path) {
            AiProtocol.SaveMessagePath -> {
                val payload = AiProtocol.decode(messageEvent.data)
                Log.d(SAVE_TAG, "Received save payload: $payload")
                val parts = payload.split("||")
                if (parts.size >= 4) {
                    val reqId = parts[0]
                    val uInput = parts[1]
                    val mOutput = parts[2]
                    val mName = parts[3]

                    val app = application as WearAiApplication
                    app.applicationScope.launch(Dispatchers.IO) {
                        try {
                            val db = AppDatabase.getInstance(applicationContext)
                            val saved = db.saveMessage(reqId, mName, uInput, mOutput)
                            if (saved || db.isMessageSaved(reqId)) {
                                val ackPayload = "$reqId||saved"
                                val ackBytes = AiProtocol.encode(ackPayload)
                                sendDirectMessage(messageEvent.sourceNodeId, AiProtocol.SaveAckPath, ackBytes)
                                Log.d(SAVE_TAG, "Save SUCCESS for reqId=$reqId, ACK sent")
                            } else {
                                Log.e(SAVE_TAG, "Save FAILED for reqId=$reqId")
                            }
                        } catch (e: Exception) {
                            Log.e(SAVE_TAG, "Error saving message $reqId: ${e.message}", e)
                        }
                    }
                }
                return
            }
            AiProtocol.UnsaveMessagePath -> {
                val reqId = AiProtocol.decode(messageEvent.data)
                Log.d(SAVE_TAG, "Received unsave request for $reqId")
                val app = application as WearAiApplication
                app.applicationScope.launch(Dispatchers.IO) {
                    try {
                        val db = AppDatabase.getInstance(applicationContext)
                        db.unsaveMessage(reqId)
                        val ackPayload = "$reqId||unsaved"
                        val ackBytes = AiProtocol.encode(ackPayload)
                        sendDirectMessage(messageEvent.sourceNodeId, AiProtocol.SaveAckPath, ackBytes)
                        Log.d(SAVE_TAG, "Unsave SUCCESS for reqId=$reqId, ACK sent")
                    } catch (e: Exception) {
                        Log.e(SAVE_TAG, "Error unsaving message $reqId: ${e.message}", e)
                    }
                }
                return
            }
            AiProtocol.RequestPath -> {
                // Process prompt inference below
            }
            else -> return
        }

        val app = application as WearAiApplication
        val requestText = AiProtocol.decode(messageEvent.data)
        CrashLogger.recordCheckpoint(this, "Decoded DataLayer text: $requestText")
        DiagnosticTracker.log("Decoded: $requestText")
        
        if (requestText.isBlank()) {
            DiagnosticTracker.log("Error: Request is blank")
            return
        }

        val nodeId = messageEvent.sourceNodeId

        if (requestText == "PING") {
            DiagnosticTracker.log("DataLayer Ping received! Sending PONG...")
            app.applicationScope.launch(Dispatchers.IO) {
                sendResponse(nodeId, "PONG")
            }
            return
        }

        app.conversationMemory.addUserMessage(requestText)
        val historySnapshot = app.conversationMemory.snapshot()

        val requestId = UUID.randomUUID().toString().take(8)

        app.applicationScope.launch(Dispatchers.IO) {
            try {
                checkConnectedNodes()

                val modelReadyTime = System.currentTimeMillis()
                Log.i("PERF", "[2/5] MODEL_READY: Model active check passed in ${modelReadyTime - rxTime} ms for reqId=$requestId")
                CrashLogger.recordCheckpoint(this@AiRequestListenerService, "Resolving engine for DataLayer prompt: $requestText")

                var seq = 0
                val sendChannel = Channel<String>(Channel.UNLIMITED)

                val senderJob = launch(Dispatchers.IO) {
                    for (chunkText in sendChannel) {
                        sendStreamChunk(nodeId, requestId, seq++, chunkText)
                    }
                }

                val sentenceChunker = SentenceChunker { chunkText ->
                    sendChannel.trySend(chunkText)
                }

                val fullResponse = app.resolveLocalInferenceEngine().generateResponseStream(
                    request = requestText,
                    history = historySnapshot,
                    onChunk = { chunk ->
                        sentenceChunker.appendToken(chunk)
                    }
                )

                sentenceChunker.flush()
                sendChannel.close()
                senderJob.join()

                val totalDuration = System.currentTimeMillis() - rxTime
                Log.i("PERF", "[5/5] WATCH_TX: Stream completed in $totalDuration ms total (response length: ${fullResponse.length} chars)")
                CrashLogger.recordCheckpoint(this@AiRequestListenerService, "Stream [$requestId] finished (${fullResponse.length} chars)")
                DiagnosticTracker.log("Stream [$requestId] generated (${fullResponse.length} chars)")
                
                app.conversationMemory.addAssistantMessage(fullResponse)
                
                val responseToSend = if (fullResponse.isNotBlank()) {
                    fullResponse
                } else {
                    "Model boş cevap döndürdü."
                }

                withTimeout(10000) {
                    sendStreamEnd(nodeId, requestId, seq, "$responseToSend||${LlamaCppManager.getLoadedModelPath() ?: ""}")
                }
                DiagnosticTracker.log("Final reply sent successfully")
            } catch (e: Exception) {
                Log.e("WATCH_TX", "LLM DataLayer execution error: ${e.message}", e)
                CrashLogger.logCrash(this@AiRequestListenerService, "DataLayer Stream Error", e)
                DiagnosticTracker.log("Process Error: ${e.message}")
                val realError = "Model çalıştırılamadı: ${e.message ?: "Bilinmeyen hata"}"
                runCatching { 
                    withTimeout(5000) { sendResponse(nodeId, realError) }
                }
            }
        }
    }

    private suspend fun checkConnectedNodes() {
        runCatching {
            val nodes = Wearable.getNodeClient(applicationContext).connectedNodes.awaitValue()
            Log.d("WATCH_TX", "connectedNodes count = ${nodes.size}")
            if (nodes.isEmpty()) {
                Log.w("WATCH", "WATCH: bağlı node yok, eşleşmeyi kontrol et")
                DiagnosticTracker.log("WATCH: bağlı node yok, eşleşmeyi kontrol et")
            } else {
                nodes.forEach { Log.d("WATCH_TX", "Connected node: id=${it.id}, displayName=${it.displayName}, isNearby=${it.isNearby}") }
            }
        }.onFailure { e ->
            Log.e("WATCH_TX", "connectedNodes query failed: ${e.message}")
        }
    }

    private suspend fun sendDirectMessage(nodeId: String, path: String, bytes: ByteArray) {
        if (nodeId.isBlank()) return
        withContext(Dispatchers.IO) {
            runCatching {
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(nodeId, path, bytes)
                    .addOnSuccessListener {
                        Log.i("WATCH_TX", "cevap gönderildi: nodeId=$nodeId, path=$path, size=${bytes.size}")
                    }
                    .addOnFailureListener { e ->
                        Log.e("WATCH_TX", "cevap gönderme HATA: nodeId=$nodeId, path=$path, err=${e.message}", e)
                    }
                    .awaitValue()
            }.onFailure { e ->
                Log.e("WATCH_TX", "Failed sending direct message to $nodeId: ${e.message}", e)
            }
        }
    }

    private suspend fun sendStreamChunk(nodeId: String, requestId: String, seq: Int, chunk: String) {
        if (nodeId.isBlank() || chunk.isBlank()) return
        sendDirectMessage(nodeId, AiProtocol.StreamPath, AiProtocol.encode(chunk))
    }

    private suspend fun sendStreamEnd(nodeId: String, requestId: String, seq: Int, fullResponse: String) {
        if (nodeId.isBlank()) return
        sendDirectMessage(nodeId, AiProtocol.StreamEndPath, AiProtocol.encode(fullResponse))
    }

    private suspend fun sendResponse(nodeId: String, response: String) {
        if (nodeId.isBlank()) return
        sendDirectMessage(nodeId, AiProtocol.ResponsePath, AiProtocol.encode(response))
    }
}
