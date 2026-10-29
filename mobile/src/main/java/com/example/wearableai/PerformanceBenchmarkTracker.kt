package com.example.wearableai

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

data class BenchmarkMetrics(
    val modelId: String,
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val totalRamGb: Float,
    var modelLoadTimeMs: Long = 0L,
    var timeToFirstChunkMs: Long = 0L,
    var totalInferenceTimeMs: Long = 0L,
    var generatedChunkCount: Int = 0,
    var totalCharsGenerated: Int = 0,
    var charsPerSecond: Float = 0f,
    var endToEndLatencyMs: Long = 0L,
    var transportLatencyMs: Long = 0L,
    var peakRamMb: Long = 0L,
    var thermalStatus: String = "NORMAL",
    var isThermalThrottled: Boolean = false
)

object PerformanceBenchmarkTracker {
    private const val TAG = "PERF_BENCHMARK"
    
    private var currentMetrics: BenchmarkMetrics? = null
    private var inferenceStartTimeMs: Long = 0L
    private var firstChunkTimeMs: Long = 0L

    fun startInferenceSession(context: Context, modelId: String): BenchmarkMetrics {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        val totalRam = memoryInfo.totalMem / 1073741824f

        val thermalStatusStr = getThermalStatusString(context)
        val isThrottled = isDeviceThrottled(context)

        val metrics = BenchmarkMetrics(
            modelId = modelId,
            totalRamGb = totalRam,
            peakRamMb = (memoryInfo.totalMem - memoryInfo.availMem) / 1048576L,
            thermalStatus = thermalStatusStr,
            isThermalThrottled = isThrottled
        )
        currentMetrics = metrics
        inferenceStartTimeMs = SystemClock.elapsedRealtime()
        firstChunkTimeMs = 0L
        
        Log.d(TAG, "=== INFERENCE BENCHMARK STARTED [Model: $modelId, Device: ${metrics.deviceModel}, Thermal: $thermalStatusStr] ===")
        DiagnosticTracker.log("BENCHMARK START: $modelId (Thermal: $thermalStatusStr)")
        return metrics
    }

    fun recordFirstChunk() {
        if (firstChunkTimeMs == 0L) {
            firstChunkTimeMs = SystemClock.elapsedRealtime()
            val ttft = firstChunkTimeMs - inferenceStartTimeMs
            currentMetrics?.timeToFirstChunkMs = ttft
            Log.d(TAG, "Time To First Chunk (TTFT): ${ttft}ms")
            DiagnosticTracker.log("BENCHMARK TTFT: ${ttft}ms")
        }
    }

    fun recordChunk(chunkText: String) {
        currentMetrics?.let {
            it.generatedChunkCount++
            it.totalCharsGenerated += chunkText.length
        }
    }

    fun finishInferenceSession(context: Context, totalOutputLength: Int) {
        val endTime = SystemClock.elapsedRealtime()
        val duration = endTime - inferenceStartTimeMs
        
        currentMetrics?.let { m ->
            m.totalInferenceTimeMs = duration
            if (m.totalCharsGenerated == 0) m.totalCharsGenerated = totalOutputLength
            if (duration > 0) {
                m.charsPerSecond = (m.totalCharsGenerated.toFloat() / duration) * 1000f
            }
            if (m.timeToFirstChunkMs == 0L) {
                m.timeToFirstChunkMs = duration
            }

            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val memoryInfo = android.app.ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)
            m.peakRamMb = (memoryInfo.totalMem - memoryInfo.availMem) / 1048576L

            Log.d(TAG, """
                === INFERENCE BENCHMARK COMPLETED ===
                Model: ${m.modelId}
                Device: ${m.deviceModel} (RAM: %.1f GB)
                TTFT: ${m.timeToFirstChunkMs} ms
                Total Time: ${m.totalInferenceTimeMs} ms
                Generated Chunks: ${m.generatedChunkCount}
                Chars/Sec: %.2f
                Peak RAM: ${m.peakRamMb} MB
                Thermal: ${m.thermalStatus} (Throttled: ${m.isThermalThrottled})
                ====================================
            """.trimIndent().format(m.totalRamGb, m.charsPerSecond))

            DiagnosticTracker.log("BENCHMARK COMPLETE: TTFT=${m.timeToFirstChunkMs}ms, Duration=${m.totalInferenceTimeMs}ms, Speed=%.1f char/s".format(m.charsPerSecond))
        }
    }

    fun getThermalStatusString(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "NONE"
                PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
                PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
                PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
                PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
                else -> "UNKNOWN"
            }
        }
        return "N/A"
    }

    fun isDeviceThrottled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        }
        return false
    }
}
