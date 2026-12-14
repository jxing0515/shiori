package logcat

import shiori.log.JvmLog
import shiori.log.JvmLogLevel

/**
 * JVM stand-in for `com.squareup.logcat`'s public surface.
 *
 * The Android library is Android-only because it writes to `android.util.Log`. Upstream
 * Komikku sources import `logcat.LogPriority` / `logcat.asLog` / `logcat.logcat` in ~40 files,
 * so the JVM port reproduces exactly that API (same package, same names) and routes it to
 * [JvmLog] instead of rewriting every call site. This is a *library* shim, not an Android
 * framework stub: nothing here touches `android.*`.
 *
 * See core-common/PORT_MANIFEST.md.
 */
enum class LogPriority(val priority: Int) {
    VERBOSE(2),
    DEBUG(3),
    INFO(4),
    WARN(5),
    ERROR(6),
    ASSERT(7),
}

/** Renders a throwable the way `logcat` does: class + message + full stack trace. */
fun Throwable.asLog(): String = JvmLog.stackTraceOf(this)

/**
 * Core logging entry point. Mirrors `com.squareup.logcat.logcat`:
 * priority + optional throwable + optional tag + lazy message.
 */
inline fun Any.logcat(
    priority: LogPriority = LogPriority.DEBUG,
    throwable: Throwable? = null,
    tag: String? = null,
    message: () -> String = { "" },
) {
    val callerTag = tag ?: this::class.java.simpleName
    JvmLog.log(priority.priority, callerTag, message(), throwable)
}

/** Priority accessors used by settings screens (mirrors `logcat`'s helpers). */
fun LogPriority.toJvmLevel(): JvmLogLevel = JvmLogLevel.fromPriority(priority)
