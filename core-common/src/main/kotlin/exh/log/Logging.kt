package exh.log

import shiori.log.JvmLog

/**
 * JVM replacement for upstream `exh.log.Logging` (which is built on XLog + android.util.Log).
 *
 * Public call-site API is preserved on purpose: `xLogE/xLogW/xLogD/xLogI/xLog(...)`,
 * [LogLevel], [ResettableLogger], `safeXLogTag`. Only the backend changed. `androidLevel`
 * is kept as a property name (value == priority) so copied call sites stay valid.
 *
 * See core-common/PORT_MANIFEST.md.
 */
class Logger internal constructor(
    private val tag: String,
    private val stackTrace: Boolean = false,
) {
    fun d(log: Any?) = log(LogLevel.Debug.int, log)
    fun i(log: Any?) = log(LogLevel.Info.int, log)
    fun w(log: Any?) = log(LogLevel.Warn.int, log)
    fun e(log: Any?) = log(LogLevel.Error.int, log)

    fun d(log: Any?, e: Throwable?) = log(LogLevel.Debug.int, log, e)
    fun i(log: Any?, e: Throwable?) = log(LogLevel.Info.int, log, e)
    fun w(log: Any?, e: Throwable?) = log(LogLevel.Warn.int, log, e)
    fun e(log: Any?, e: Throwable?) = log(LogLevel.Error.int, log, e)

    fun log(level: Int, log: Any?, e: Throwable? = null) {
        val rendered = when (log) {
            null -> "null"
            is String -> log
            else -> log.toString()
        }
        JvmLog.log(level, tag, rendered, if (stackTrace) e ?: generateStackTrace() else e)
    }

    fun json(json: String) = log(LogLevel.Debug.int, json)
    fun xml(xml: String) = log(LogLevel.Debug.int, xml)

    private fun generateStackTrace(): Throwable = Throwable("stack trace requested")
}

object Loggers {
    fun tag(tag: String): Logger = Logger(tag)
}

private fun Any.xLog(): Logger = Logger(this::class.java.simpleName)

private fun Any.xLogStack(): Logger = Logger(this::class.java.simpleName, stackTrace = true)

fun Any.safeXLogTag(
    tag: String = (this::class.java.enclosingClass?.simpleName ?: this::class.java.simpleName),
): Logger? = Logger(tag)

fun Any.safeXLogStackTag(
    tag: String = (this::class.java.enclosingClass?.simpleName ?: this::class.java.simpleName),
): Logger? = Logger(tag, stackTrace = true)

private fun formatSafely(format: String, args: Array<out Any?>): String =
    runCatching { String.format(format, *args) }.getOrDefault(format)

fun Any.xLogE(log: String) = xLog().e(log)
fun Any.xLogW(log: String) = xLog().w(log)
fun Any.xLogD(log: String) = xLog().d(log)
fun Any.xLogI(log: String) = xLog().i(log)
fun Any.xLog(logLevel: LogLevel, log: String) {
    if (logLevel is LogLevel.None) return
    xLog().log(logLevel.int, log)
}
fun Any.xLogJson(log: String) = xLog().json(log)
fun Any.xLogXML(log: String) = xLog().xml(log)

fun Any.xLogE(log: String, e: Throwable) = xLogStack().e(log, e)
fun Any.xLogW(log: String, e: Throwable) = xLogStack().w(log, e)
fun Any.xLogD(log: String, e: Throwable) = xLogStack().d(log, e)
fun Any.xLogI(log: String, e: Throwable) = xLogStack().i(log, e)
fun Any.xLog(logLevel: LogLevel, log: String, e: Throwable) {
    if (logLevel is LogLevel.None) return
    xLogStack().log(logLevel.int, log, e)
}

fun Any.xLogE(log: Any?) = xLog().log(LogLevel.Error.int, log)
fun Any.xLogW(log: Any?) = xLog().log(LogLevel.Warn.int, log)
fun Any.xLogD(log: Any?) = xLog().log(LogLevel.Debug.int, log)
fun Any.xLogI(log: Any?) = xLog().log(LogLevel.Info.int, log)
fun Any.xLog(logLevel: LogLevel, log: Any?) {
    if (logLevel is LogLevel.None) return
    xLog().log(logLevel.int, log)
}

fun Any.xLogE(format: String, vararg args: Any?) = xLog().e(formatSafely(format, args))
fun Any.xLogW(format: String, vararg args: Any?) = xLog().w(formatSafely(format, args))
fun Any.xLogD(format: String, vararg args: Any?) = xLog().d(formatSafely(format, args))
fun Any.xLogI(format: String, vararg args: Any?) = xLog().i(formatSafely(format, args))
fun Any.xLog(logLevel: LogLevel, format: String, vararg args: Any) {
    if (logLevel is LogLevel.None) return
    xLog().log(logLevel.int, formatSafely(format, args))
}

/**
 * Mirrors `com.elvishew.xlog.LogLevel` values (0=NONE, 2=VERBOSE, 3=DEBUG, 4=INFO, 5=WARN,
 * 6=ERROR, 7=ASSERT) so settings screens that persist the int keep working.
 */
sealed class LogLevel(val int: Int, val androidLevel: Int) {
    object None : LogLevel(0, 0)
    object Error : LogLevel(6, 6)
    object Warn : LogLevel(5, 5)
    object Info : LogLevel(4, 4)
    object Debug : LogLevel(3, 3)
    object Verbose : LogLevel(2, 2)
    object All : LogLevel(1, 2)

    val name get() = getLevelName(this)
    val shortName get() = getLevelShortName(this)

    companion object {
        fun getLevelName(logLevel: LogLevel): String = when (logLevel) {
            None -> "NONE"
            Error -> "ERROR"
            Warn -> "WARN"
            Info -> "INFO"
            Debug -> "DEBUG"
            Verbose -> "VERBOSE"
            All -> "ALL"
        }

        fun getLevelShortName(logLevel: LogLevel): String = when (logLevel) {
            None -> ""
            Error -> "E"
            Warn -> "W"
            Info -> "I"
            Debug -> "D"
            Verbose -> "V"
            All -> "A"
        }

        fun values() = listOf(
            None,
            Error,
            Warn,
            Info,
            Debug,
            Verbose,
            All,
        )
    }
}

@Deprecated("Use proper throwable function", ReplaceWith("""xLogE("", log)"""))
fun Any.xLogE(log: Throwable) = xLogStack().e(log.toString(), log)

@Deprecated("Use proper throwable function", ReplaceWith("""xLogW("", log)"""))
fun Any.xLogW(log: Throwable) = xLogStack().w(log.toString(), log)

@Deprecated("Use proper throwable function", ReplaceWith("""xLogD("", log)"""))
fun Any.xLogD(log: Throwable) = xLogStack().d(log.toString(), log)

@Deprecated("Use proper throwable function", ReplaceWith("""xLogI("", log)"""))
fun Any.xLogI(log: Throwable) = xLogStack().i(log.toString(), log)

@Deprecated("Use proper throwable function", ReplaceWith("""xLog(logLevel, "", log)"""))
fun Any.xLog(logLevel: LogLevel, log: Throwable) {
    if (logLevel is LogLevel.None) return
    xLogStack().log(logLevel.int, log.toString(), log)
}
