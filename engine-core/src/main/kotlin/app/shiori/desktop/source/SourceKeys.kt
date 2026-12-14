package app.shiori.desktop.source

import shiori.log.JvmLog
import shiori.log.JvmLogLevel

/**
 * Maps the UI's string source id (a `SourceHostApi` DTO id) to the database's
 * `Manga.source: Long` — T5's wiring point #3.
 *
 * Every Komikku source has a 64-bit `Source.id`; the host serializes it as a string because it
 * can exceed JavaScript's safe integer range. The DTO id is therefore exactly
 * `Source.id.toString()`, so the real mapping is a plain `toLong()`.
 *
 * The previous FNV-1a hash placeholder is kept *only* as a documented fallback for non-numeric
 * ids (the in-memory demo catalogue used by unit tests). With that fallback every real manga's
 * reading progress would be stored under a key nothing else reads — the symptom is hidden
 * (the reader shows a page number but always starts from page 1).
 */
object SourceKeys {

    /** `true` when [sourceId] is a real extension source id (numeric). */
    fun isNumeric(sourceId: String): Boolean = sourceId.toLongOrNull() != null

    /**
     * Database key for [sourceId].
     *
     * Falls back to [legacyDemoKey] only for ids that are not numeric (demo fixtures in tests).
     * Production ids are always numeric; the composition root logs a warning if one is not.
     */
    fun of(sourceId: String): Long = sourceId.toLongOrNull() ?: legacyDemoKey(sourceId)

    /** Old T5 placeholder; kept so demo-catalogue tests keep their expectations. */
    fun legacyDemoKey(sourceId: String): Long {
        var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        for (char in sourceId) {
            hash = hash xor char.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash and Long.MAX_VALUE
    }

    /** The resolver function injected into `ReaderDataBridge` by the composition root. */
    fun resolver(): (String) -> Long = { sourceId ->
        val key = of(sourceId)
        if (!isNumeric(sourceId)) {
            // Not fatal: demo fixtures use non-numeric ids. A real extension source id is numeric,
            // so this line appearing for a network source means a host DTO regression.
            JvmLog.log(
                JvmLogLevel.WARN.priority,
                "SourceKeys",
                "non-numeric source id '$sourceId' fell back to legacy key $key",
            )
        }
        key
    }

    /** One-line provenance for the smoke/E2E report. */
    fun describe(sampleIds: Collection<String>): String =
        if (sampleIds.isEmpty()) {
            "sourceKeys=none"
        } else {
            "sourceKeys=" + sampleIds.take(3).joinToString(",") { "$it->${of(it)}" }
        }
}
