package com.example.wearableai

import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

object EmulatorBridge {
    private const val TAG = "EmulatorBridge"
    private const val INCOMING_PORT = 5602 // Phone listens here

    private var serverJob: Job? = null
    private var currentServerSocket: ServerSocket? = null
    private val _connectionCount = MutableStateFlow(0)
    val connectionCount = _connectionCount.asStateFlow()

    fun isServerActive(): Boolean = currentServerSocket != null && !currentServerSocket!!.isClosed

    fun startServer(scope: CoroutineScope, onMessage: (String, (String) -> Unit) -> Unit) {
        cleanup()
        
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val serverSocket = ServerSocket()
                serverSocket.reuseAddress = true
                serverSocket.bind(InetSocketAddress("0.0.0.0", INCOMING_PORT))
                
                currentServerSocket = serverSocket
                DiagnosticTracker.log("Server Listening on $INCOMING_PORT")
                
                while (isActive) {
                    val client = try {
                        serverSocket.accept()
                    } catch (e: Exception) {
                        break
                    }
                    
                    _connectionCount.value += 1
                    launch(Dispatchers.IO) {
                        try {
                            client.soTimeout = 45000 // 45 seconds for full LLM inference session
                            val inputStream = client.getInputStream()
                            val reader = inputStream.bufferedReader()
                            
                            val line = reader.readLine()
                            if (!line.isNullOrEmpty()) {
                                Log.d(TAG, "Incoming socket message: $line")
                                val writer = PrintWriter(client.getOutputStream(), true)

                                if (line == "PING") {
                                    writer.println("PONG")
                                    writer.flush()
                                    DiagnosticTracker.log("<<< Sent PONG on socket")
                                } else {
                                    val responseDeferred = CompletableDeferred<String>()
                                    onMessage(line) { response ->
                                        responseDeferred.complete(response)
                                    }
                                    
                                    // Await LLM response completion before closing socket
                                    val response = responseDeferred.await()
                                    writer.println(response.replace("\n", " ").trim())
                                    writer.flush()
                                    DiagnosticTracker.log("<<< Sent LLM response on socket (${response.length} chars)")
                                }
                            } else {
                                DiagnosticTracker.log("Recv: [Empty/Null]")
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Socket Error: ${e.message}", e)
                            DiagnosticTracker.log("Socket Error: ${e.message}")
                        } finally {
                            try { client.close() } catch (e: Exception) {}
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Server Error: ${e.message}", e)
                DiagnosticTracker.log("Server Error: ${e.message}")
            } finally {
                cleanup()
            }
        }
    }

    suspend fun testLocalServer(): Result<Unit> = withContext(Dispatchers.IO) {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress("127.0.0.1", INCOMING_PORT), 1000)
            val writer = socket.getOutputStream().bufferedWriter()
            writer.write("PING")
            writer.newLine()
            writer.flush()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try { socket?.close() } catch (e: Exception) {}
        }
    }

    private fun cleanup() {
        serverJob?.cancel()
        try {
            currentServerSocket?.close()
        } catch (e: Exception) { /* ignore */ }
        currentServerSocket = null
    }
}
