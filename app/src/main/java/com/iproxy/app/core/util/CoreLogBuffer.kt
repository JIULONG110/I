package com.iproxy.app.core.util

import com.iproxy.app.data.model.LogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 进程内线程安全日志环形缓冲区，供设置/日志页面实时展示与导出排查
 */
object CoreLogBuffer {

    private const val MAX_ENTRIES = 500
    private val lock = Any()
    private val queue = ArrayDeque<LogEntry>(MAX_ENTRIES)

    private val _logsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logsFlow: StateFlow<List<LogEntry>> = _logsFlow.asStateFlow()
    @Volatile private var relay: ((String, String, String) -> Unit)? = null

    fun setRelay(callback: ((String, String, String) -> Unit)?) {
        relay = callback
    }

    fun i(tag: String, message: String) = append("INFO", tag, message)

    fun w(tag: String, message: String) = append("WARN", tag, message)

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) "$message: ${throwable.message}" else message
        append("ERROR", tag, full)
    }

    fun append(level: String, tag: String, message: String) {
        val sanitized = FormatUtils.redactSensitiveText(message)
        synchronized(lock) {
            if (queue.size >= MAX_ENTRIES) {
                queue.removeFirst()
            }
            queue.addLast(LogEntry(level = level, tag = tag, message = sanitized))
            _logsFlow.value = queue.toList()
        }
        runCatching { relay?.invoke(level, tag, sanitized) }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
            _logsFlow.value = emptyList()
        }
    }

    fun exportAsText(): String {
        synchronized(lock) {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return queue.joinToString("\n") { entry ->
                "${format.format(Date(entry.timestampMs))} [${entry.level}][${entry.tag}] ${entry.message}"
            }
        }
    }
}
