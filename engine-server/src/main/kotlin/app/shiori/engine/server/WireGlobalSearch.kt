package app.shiori.engine.server

import kotlinx.serialization.Serializable

/** T71: one source's slice of a global (multi-source) search. */
@Serializable
internal data class WireSearchGroup(
    val sourceId: String,
    val sourceName: String,
    val lang: String,
    val mangas: List<WireManga>,
    val hasNextPage: Boolean,
)

/** A source that could not answer, with the extension's own message. Never silently dropped. */
@Serializable
internal data class WireSearchFailure(
    val sourceId: String,
    val sourceName: String,
    val message: String,
)

/**
 * T71: global search — the upstream "search across sources" page.
 *
 * `completed` + `failed` always add up to `sources`: a partial answer is reported as partial, not
 * as "no results".
 */
@Serializable
internal data class WireGlobalSearchResponse(
    val query: String,
    val page: Int,
    val sources: Int,
    val completed: Int,
    val failed: Int,
    val timeoutMillis: Long,
    val groups: List<WireSearchGroup>,
    val failures: List<WireSearchFailure>,
) {
    val total: Int get() = groups.sumOf { it.mangas.size }
}
