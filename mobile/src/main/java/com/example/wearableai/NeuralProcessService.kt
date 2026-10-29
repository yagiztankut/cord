package com.example.wearableai

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Foreground Service keeping Neural Hub alive during inference.
 * Guarantees startForeground is called immediately in onCreate and onStartCommand
 * before any stopSelf() or stopService() is processed.
 */
class NeuralProcessService : Service() {

    companion object {
        private const val TAG = "NeuralService"
        private const val CHANNEL_ID = "neural_process_channel"
        private const val NOTIFICATION_ID = 1001

        private const val ACTION_START = "com.example.wearableai.action.START"
        private const val ACTION_STOP = "com.example.wearableai.action.STOP"

        fun start(context: Context) {
            try {
                val intent = Intent(context, NeuralProcessService::class.java).apply {
                    action = ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "NeuralProcessService start requested successfully")
            } catch (e: Throwable) {
                Log.e(TAG, "NeuralProcessService start failed: ${e.message}", e)
                DiagnosticTracker.log("NeuralService Error: Failed to start service: ${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, NeuralProcessService::class.java).apply {
                    action = ACTION_STOP
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "NeuralProcessService stop requested")
            } catch (e: Throwable) {
                Log.e(TAG, "NeuralProcessService stop failed: ${e.message}", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "NeuralProcessService onCreate started")
        createNotificationChannel()
        promoteToForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "NeuralProcessService onStartCommand executed, action=${intent?.action}")
        
        // GUARANTEE: ALWAYS promote to foreground first, regardless of intent action or stop request
        promoteToForeground()

        if (intent?.action == ACTION_STOP) {
            Log.d(TAG, "ACTION_STOP received in onStartCommand - stopping service after startForeground guarantee")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        try {
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Neural Hub Active")
                .setContentText("Model çalışıyor")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            Log.d(TAG, "startForeground executed successfully in NeuralProcessService")
        } catch (e: Throwable) {
            Log.e(TAG, "startForeground failed in NeuralProcessService: ${e.message}", e)
            DiagnosticTracker.log("NeuralService Error: startForeground failed: ${e.message}")
            CrashLogger.logCrash(this, "NeuralService startForeground Error", e)
        }
    }

    private fun createNotificationChannel() {
        try {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Neural Processing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps AI inference alive in the background"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
            Log.d(TAG, "NotificationChannel created successfully")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to create NotificationChannel: ${e.message}", e)
            DiagnosticTracker.log("NeuralService Error: NotificationChannel failed: ${e.message}")
        }
    }
}
