package shiori.log

import java.io.File
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shiori's JVM logging backend.
 *
 * Why this exists (ADR-0001 D4): upstream Komikku logs through two Android-only stacks,
 * `android.util.Log` (via `logcat`) and XLog (`com.elvishew.xlog`). Neither runs on a plain
 * JVM. Instead of fake Android classes, the JVM port keeps the *call sites* untouched and
 * reroutes them here:
 *
 * - `logcat.logcat` / `tachiyomi.core.common.util.system.logcat` -> [logcat.Logcat]
 * - `exh.log.xLog*` -> [exh.log.Logging]
 *
 * Output goes to stderr always (so a headless smoke run captures it) and additionally to a
 * rotating-free log file once [attachFile] is called (the desktop app points it at
 * `<dataDir>/logs/shiori.log`).
 */
enum class JvmLogLevel(val priority: Int, val label: String) {
    VERBOSE(2, "V"),
    DEBUG(3, "D"),
    INFO(4, "I"),
    WARN(5, "W"),
    ERROR(6, "E"),
    ASSERT(7, "A"),
    ;

    companion object {
        fun fromPriority(priority: Int): JvmLogLevel = entries.firstOrNull { it.priority == priority } ?: DEBUG
    }
}

object JvmLog {

    private val timestampFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    private val sinks = CopyOnWriteArrayList<(String) -> Unit>()

    @Volatile
    private var minimumPriority: Int = JvmLogLevel.VERBOSE.priority

    @Volatile
    private var fileWriter: PrintWriter? = null

    /** Drops anything below [level]. Defaults to VERBOSE (log everything). */
    fun setMinimumLevel(level: JvmLogLevel) {
        minimumPriority = level.priority
    }

    fun minimumLevel(): JvmLogLevel = JvmLogLevel.fromPriority(minimumPriority)

    /** Appends every record to [file], creating parent directories as needed. */
    @Synchronized
    fun attachFile(file: File) {
        file.parentFile?.mkdirs()
        fileWriter?.flush()
        fileWriter = PrintWriter(OutputStreamWriter(java.io.FileOutputStream(file, true), Charsets.UTF_8), true)
    }

    @Synchronized
    fun detachFile() {
        fileWriter?.flush()
        fileWriter?.close()
        fileWriter = null
    }

    fun addSink(sink: (String) -> Unit) {
        sinks += sink
    }

    fun removeSink(sink: (String) -> Unit) {
        sinks -= sink
    }

    fun isEnabled(priority: Int): Boolean = priority >= minimumPriority

    /**
     * Emits one record. [priority] follows the Android/`logcat.LogPriority` numeric scale
     * (2=VERBOSE .. 7=ASSERT) so callers can pass values straight through.
     */
    fun log(priority: Int, tag: String?, message: String, throwable: Throwable? = null) {
        if (!isEnabled(priority)) return

        val level = JvmLogLevel.fromPriority(priority)
        val line = buildString {
            append(LocalDateTime.now().format(timestampFormat))
            append(' ')
            append(level.label)
            append('/')
            append(tag?.takeIf { it.isNotBlank() } ?: "Shiori")
            append(": ")
            append(message)
            if (throwable != null) {
                if (message.isNotBlank()) append('\n')
                append(stackTraceOf(throwable))
            }
        }

        System.err.println(line)
        sinks.forEach { runCatching { it(line) } }

        synchronized(this) {
            fileWriter?.println(line)
        }
    }

    fun stackTraceOf(throwable: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { throwable.printStackTrace(it) }
        return sw.toString().trimEnd()
    }
}
