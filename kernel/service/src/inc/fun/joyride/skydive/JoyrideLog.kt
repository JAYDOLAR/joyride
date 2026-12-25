package inc.`fun`.joyride.skydive

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Structured, privacy-safe logger that mirrors to Logcat ("Joyride") AND a rolling
 * on-device file (files/diagnostics/joyride.log, 512 KB cap + 1 backup) so small
 * vendor logcat ring buffers (e.g. 256 KiB) never lose session performance traces.
 *
 * Never log API keys, raw transcripts, passwords, or typed text contents.
 */
object JoyrideLog {
    private const val TAG = "Joyride"
    private const val DIR_NAME = "diagnostics"
    private const val FILE_NAME = "joyride.log"
    private const val PREV_NAME = "joyride.prev.log"
    private const val MAX_FILE_BYTES = 512L * 1024L
    private const val MAX_LINE_CHARS = 1_200

    private val API_KEY_PATTERN = Regex("""(AQ\.[A-Za-z0-9_\-]{10,}|AIza[A-Za-z0-9_\-]{10,}|sk-[A-Za-z0-9_\-]{12,})""")
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "Joyride-log").apply { isDaemon = true }
    }
    private val writesSinceRotateCheck = AtomicInteger()
    @Volatile private var logDir: File? = null

    fun init(context: Context) {
        if (logDir != null) return
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        logDir = dir
        writer.execute { runCatching { if (!dir.exists()) dir.mkdirs() } }
    }

    internal fun redact(text: String?): String =
        text?.replace(API_KEY_PATTERN, "<redacted>").orEmpty()

    internal fun formatLine(level: Char, event: String, fields: String, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(nowMs))
        val body = if (fields.isEmpty()) event else "$event $fields"
        return "$stamp $level/$TAG: ${redact(body).take(MAX_LINE_CHARS)}"
    }

    private fun emit(level: Char, event: String, fields: String, throwable: Throwable? = null) {
        val clean = redact(if (fields.isEmpty()) event else "$event $fields").take(MAX_LINE_CHARS)
        when (level) {
            'D' -> Log.d(TAG, clean, throwable)
            'W' -> Log.w(TAG, clean, throwable)
            'E' -> Log.e(TAG, clean, throwable)
            else -> Log.i(TAG, clean, throwable)
        }
        val dir = logDir ?: return
        val line = formatLine(level, event, fields)
        val errSuffix = if (throwable != null) " err=${throwable.javaClass.simpleName}:${redact(throwable.message).take(160)}" else ""
        writer.execute {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, FILE_NAME)
                if (writesSinceRotateCheck.incrementAndGet() % 32 == 0 && file.exists() && file.length() > MAX_FILE_BYTES) {
                    val prev = File(dir, PREV_NAME)
                    if (prev.exists()) prev.delete()
                    file.renameTo(prev)
                }
                file.appendText(line + errSuffix + "\n")
            }
        }
    }

    fun d(event: String, fields: String = "") = emit('D', event, fields)
    fun i(event: String, fields: String = "") = emit('I', event, fields)
    fun w(event: String, fields: String = "", throwable: Throwable? = null) = emit('W', event, fields, throwable)
    fun e(event: String, fields: String = "", throwable: Throwable? = null) = emit('E', event, fields, throwable)

    fun readTail(context: Context, maxBytes: Int = 24_000): String {
        init(context)
        val dir = logDir ?: return "Diagnostics unavailable."
        val active = File(dir, FILE_NAME)
        val prev = File(dir, PREV_NAME)
        val combined = buildString {
            if (prev.exists() && active.length() < maxBytes) {
                val tailPrev = readFileTail(prev, (maxBytes - active.length().toInt()).coerceAtLeast(0))
                if (tailPrev.isNotEmpty()) append(tailPrev).append('\n')
            }
            if (active.exists()) append(readFileTail(active, maxBytes))
        }.trim()
        return combined.ifEmpty { "No diagnostics recorded yet. Start a Joyride session to capture logs." }
    }

    fun clear(context: Context): Boolean {
        init(context)
        val dir = logDir ?: return false
        return runCatching {
            File(dir, FILE_NAME).delete()
            File(dir, PREV_NAME).delete()
            true
        }.getOrDefault(false)
    }

    private fun readFileTail(file: File, maxBytes: Int): String {
        if (maxBytes <= 0 || !file.exists()) return ""
        val len = file.length()
        if (len <= maxBytes) return file.readText()
        return java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(len - maxBytes)
            val buf = ByteArray(maxBytes)
            val read = raf.read(buf)
            if (read <= 0) "" else String(buf, 0, read).substringAfter('\n', "")
        }
    }
}
