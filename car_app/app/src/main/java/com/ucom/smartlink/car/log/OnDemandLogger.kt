package com.ucom.smartlink.car.log

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * On-demand logger:
 * - When disabled (default), avoids disk I/O and frequent UI churn to save battery and flash wear.
 * - Critical errors are still buffered in a tiny 30-line memory ring so issues remain diagnosable.
 * - When enabled by the user, records full diagnostic lines in memory (up to 400 lines) and appends to log file.
 */
class OnDemandLogger(context: Context) {
    private val logDir = File(context.applicationContext.filesDir, "logs")
    private val logFile = File(logDir, "smartlink_car.log")
    private val ring = ArrayDeque<String>(MAX_LINES)
    private val dateFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile
    var enabled: Boolean = false
        private set

    private val _linesFlow = MutableStateFlow<List<String>>(emptyList())
    val linesFlow: StateFlow<List<String>> = _linesFlow.asStateFlow()

    @Synchronized
    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
        appendInternal("SYS", if (isEnabled) "온디맨드 로그 수집 시작" else "온디맨드 로그 수집 중지", forceMemory = true)
    }

    fun d(tag: String, message: String) {
        if (!enabled) return
        appendInternal(tag, message, forceMemory = false)
    }

    fun i(tag: String, message: String) {
        if (!enabled) return
        appendInternal(tag, message, forceMemory = false)
    }

    fun w(tag: String, message: String) {
        appendInternal(tag, "WARN: $message", forceMemory = true)
    }

    fun e(tag: String, message: String) {
        appendInternal(tag, "ERR: $message", forceMemory = true)
    }

    @Synchronized
    fun clear() {
        ring.clear()
        if (logFile.exists()) {
            logFile.delete()
        }
        _linesFlow.value = emptyList()
    }

    @Synchronized
    fun exportText(): String = ring.joinToString("\n")

    @Synchronized
    private fun appendInternal(tag: String, message: String, forceMemory: Boolean) {
        if (!enabled && !forceMemory) return
        val line = "${dateFmt.format(Date())} [$tag] $message"
        val limit = if (enabled) MAX_LINES else CRITICAL_RING_LIMIT
        while (ring.size >= limit) {
            ring.removeFirst()
        }
        ring.addLast(line)
        _linesFlow.value = ring.toList()

        if (enabled) {
            runCatching {
                if (!logDir.exists()) logDir.mkdirs()
                if (logFile.exists() && logFile.length() > MAX_FILE_BYTES) {
                    val tail = logFile.readLines().takeLast(200)
                    logFile.writeText(tail.joinToString("\n") + "\n")
                }
                logFile.appendText(line + "\n")
            }
        }
    }

    companion object {
        private const val MAX_LINES = 400
        private const val CRITICAL_RING_LIMIT = 40
        private const val MAX_FILE_BYTES = 512L * 1024L
    }
}
