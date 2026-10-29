package com.example.wearableai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticTracker {
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs = _logs.asStateFlow()

    fun log(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = "[$timestamp] $message"
        synchronized(this) {
            _logs.value = (listOf(entry) + _logs.value).take(100)
        }
    }

    fun logError(t: Throwable, context: String) {
        log("ERROR ($context): ${t.message ?: t.toString()}")
        t.printStackTrace()
    }

    fun clear() {
        _logs.value = emptyList()
    }
}
