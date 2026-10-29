package com.example.wearableai

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogger {
    private const val TAG = "CrashLogger"
    private const val CRASH_FILE_NAME = "crash_logs.txt"
    private const val CHECKPOINT_FILE_NAME = "last_checkpoint.txt"

    fun init(context: Context) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            logCrash(context, "Uncaught Exception on ${thread.name}", throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    fun recordCheckpoint(context: Context, checkpointMessage: String) {
        runCatching {
            val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val entry = "[$timestamp] CHECKPOINT: $checkpointMessage\n"
            val file = File(context.filesDir, CHECKPOINT_FILE_NAME)
            file.appendText(entry)
            Log.d(TAG, entry.trim())
            DiagnosticTracker.log(entry.trim())
        }
    }

    fun logCrash(context: Context, contextName: String, throwable: Throwable) {
        runCatching {
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val stackTrace = Log.getStackTraceString(throwable)
            val logEntry = """
                =================== CRASH REPORT ===================
                Timestamp: $timestamp
                Context: $contextName
                Error: ${throwable.message}
                Type: ${throwable.javaClass.name}
                StackTrace:
                $stackTrace
                ====================================================
            """.trimIndent() + "\n\n"

            val file = File(context.filesDir, CRASH_FILE_NAME)
            file.appendText(logEntry)
            Log.e(TAG, logEntry)
        }
    }

    fun readCrashLogs(context: Context): String {
        return runCatching {
            val crashFile = File(context.filesDir, CRASH_FILE_NAME)
            val checkpointFile = File(context.filesDir, CHECKPOINT_FILE_NAME)

            buildString {
                if (checkpointFile.exists() && checkpointFile.length() > 0) {
                    append("--- LAST PROCESS CHECKPOINTS BEFORE SHUTDOWN ---\n")
                    append(checkpointFile.readText().takeLast(2500))
                    append("\n------------------------------------------------\n\n")
                }
                if (crashFile.exists() && crashFile.length() > 0) {
                    append("--- SAVED UNCAUGHT EXCEPTION STACKTRACES ---\n")
                    append(crashFile.readText().takeLast(4000))
                } else if (!checkpointFile.exists()) {
                    append("No recorded crashes or process checkpoints found.")
                }
            }
        }.getOrDefault("Failed to read crash logs.")
    }

    fun clearCrashLogs(context: Context) {
        runCatching {
            File(context.filesDir, CRASH_FILE_NAME).delete()
            File(context.filesDir, CHECKPOINT_FILE_NAME).delete()
        }
    }
}
