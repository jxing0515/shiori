package dev.icerock.moko.resources

/**
 * JVM stand-in for moko-resources' `StringResource`, kept at the same FQCN so upstream
 * source-api imports compile unchanged.
 *
 * Only the `resourceKey` is modelled. The desktop i18n resource pipeline (moko-resources
 * JVM generation vs. Compose Resources vs. build-time XML constants) is ADR-0001 R1 and
 * belongs to the i18n milestone; until then [tachiyomi.core.common.i18n.stringResource]
 * returns the key. See source-api/ABI_MANIFEST.md.
 */
data class StringResource(
    val resourceKey: String,
    val args: List<Any> = emptyList(),
)
