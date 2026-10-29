package com.example.wearableai.presentation

import android.util.Log
import kotlinx.coroutines.*
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket

object EmulatorBridge {
    private const val TAG = "EmulatorBridge"
    private const val OUTGOING_PORT = 5602 // Watch sends to Phone here

    suspend fun sendRequest(message: String, onResponse: (String) -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        val hosts = listOf("10.0.2.2", "127.0.0.1")
        var lastError: Exception? = null

        for (host in hosts) {
            try {
                Log.d(TAG, "Connecting to $host:$OUTGOING_PORT")
                val socket = Socket()
                // Fast 300ms connect timeout to fall back to DataLayer quickly if ADB port is not forwarded
                socket.connect(InetSocketAddress(host, OUTGOING_PORT), 300)
                socket.soTimeout = 15000
                
                val writer = PrintWriter(socket.getOutputStream(), true)
                writer.println(message)
                writer.flush()
                
                Log.d(TAG, "Request sent, waiting for response...")
                
                val reader = socket.getInputStream().bufferedReader()
                val response = reader.readLine()
                
                if (!response.isNullOrBlank()) {
                    Log.d(TAG, "Received response on same socket: $response")
                    onResponse(response)
                    socket.close()
                    return@withContext Result.success(Unit)
                } else {
                    Log.w(TAG, "Received empty response")
                }
                
                socket.close()
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Failed on $host: ${e.message}")
            }
        }
        Result.failure(lastError ?: Exception("Socket connection failed"))
    }
}
