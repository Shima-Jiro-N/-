package com.hoshinotsubasa.bgm.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagLogger {
    private const val DIR_NAME = "diag"
    private const val EVENTS_FILE = "events.log"
    private const val EXCEPTION_FILE = "last_exception.txt"
    private const val MAX_EVENTS_BYTES = 16 * 1024
    private const val KEEP_EVENTS_BYTES = 8 * 1024
    private val lock = Any()

    private fun timeStr(): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.JAPAN).format(Date())
    private fun dateStr(ms: Long): String = SimpleDateFormat("MM/dd HH:mm:ss", Locale.JAPAN).format(Date(ms))
    private fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun logEvent(context: Context, tag: String, message: String) {
        val line = "${timeStr()} [$tag] $message\n"
        synchronized(lock) {
            try {
                val file = File(dir(context), EVENTS_FILE)
                file.appendText(line)
                if (file.length() > MAX_EVENTS_BYTES) {
                    val bytes = file.readBytes()
                    val start = (bytes.size - KEEP_EVENTS_BYTES).coerceAtLeast(0)
                    var cut = start
                    while (cut < bytes.size && bytes[cut] != '\n'.code.toByte()) cut++
                    val trimmed = if (cut + 1 < bytes.size) bytes.copyOfRange(cut + 1, bytes.size) else bytes.copyOfRange(start, bytes.size)
                    file.writeBytes(trimmed)
                }
            } catch (_: Throwable) {}
        }
    }

    fun saveException(context: Context, tag: String, t: Throwable) {
        synchronized(lock) {
            try {
                val sw = StringWriter()
                t.printStackTrace(PrintWriter(sw))
                val stack = sw.toString().lines().take(35).joinToString("\n")
                File(dir(context), EXCEPTION_FILE).writeText("${dateStr(System.currentTimeMillis())} [$tag] ${t.javaClass.name}: ${t.message}\n$stack\n")
            } catch (_: Throwable) {}
        }
    }

    fun getExitReasonsSummary(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "API 30未満のため非対応"
        return try {
            val list = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (list.isEmpty()) "記録なし" else list.joinToString("\n") { info ->
                "${dateStr(info.timestamp)} reason=${reasonName(info.reason)} status=${info.status} desc=${info.description ?: "-"}"
            }
        } catch (e: Exception) { "取得失敗: ${e.message}" }
    }

    fun readLastException(context: Context): String = synchronized(lock) {
        val f = File(dir(context), EXCEPTION_FILE)
        if (f.exists()) f.readText().ifBlank { "なし" } else "なし"
    }

    fun readRecentEvents(context: Context, maxLines: Int = 60): String = synchronized(lock) {
        val f = File(dir(context), EVENTS_FILE)
        if (!f.exists()) return "なし"
        val lines = f.readLines()
        if (lines.isEmpty()) "なし" else lines.takeLast(maxLines).joinToString("\n")
    }

    fun clearLogs(context: Context) = synchronized(lock) {
        File(dir(context), EVENTS_FILE).delete()
        File(dir(context), EXCEPTION_FILE).delete()
    }

    private fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "CODE_$r"
    }
}
