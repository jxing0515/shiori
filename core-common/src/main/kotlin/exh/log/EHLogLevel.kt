package exh.log

import tachiyomi.core.common.preference.PreferenceStore

/**
 * JVM replacement for upstream `exh.log.EHLogLevel`.
 *
 * Upstream carries moko-resources `StringResource`s and reads SharedPreferences via a
 * `Context`. On the desktop side the titles/descriptions are plain strings (the real i18n
 * resource pipeline is M3, ADR-0001 R1) and the persisted value comes from a
 * [PreferenceStore] instead of a `Context`.
 */
enum class EHLogLevel(val title: String, val description: String) {
    MINIMAL("Minimal", "Log only essential EH messages"),
    EXTRA("Extra", "Log extra EH messages"),
    EXTREME("Extreme", "Log every EH network payload (very verbose)"),
    ;

    companion object {
        private var _curLogLevel: Int = MINIMAL.ordinal
        val curLogLevel: Int get() = _curLogLevel

        const val EH_LOG_LEVEL_PREF = "eh_log_level"

        fun defaultLogLevel(isDebugBuildType: Boolean) = if (isDebugBuildType) EXTRA.ordinal else MINIMAL.ordinal

        val currentLogLevel get() = entries.getOrNull(curLogLevel) ?: MINIMAL

        fun init(
            preferenceStore: PreferenceStore,
            isDebugBuildType: Boolean = false,
        ) {
            _curLogLevel = preferenceStore.getInt(EH_LOG_LEVEL_PREF, defaultLogLevel(isDebugBuildType)).get()
        }

        /**
         * Same as Mihon's `verboseLogging`, which is:
         * - Always follow [Companion.curLogLevel] value which user set
         * - If user hasn't set it, default value is `EXTRA` for *Debug* build type, `MINIMAL` for *Release* build type
         */
        fun isExtraLogging() = shouldLog(EXTRA)

        /**
         * Enable extremely detail `||EH-NETWORK-JSON` log by [maybeInjectEHLogger]
         */
        fun isExtremeLogging() = shouldLog(EXTREME)

        private fun shouldLog(requiredLogLevel: EHLogLevel): Boolean {
            return curLogLevel >= requiredLogLevel.ordinal
        }
    }
}
