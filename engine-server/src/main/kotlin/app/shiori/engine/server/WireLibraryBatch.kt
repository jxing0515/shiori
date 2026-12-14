package app.shiori.engine.server

import kotlinx.serialization.Serializable

/** T72: one failed key in a batch action; the rest of the batch still applies. */
@Serializable
internal data class WireLibraryBatchFailure(
    val key: String,
    val message: String,
)

/**
 * T72: shelf batch actions (upstream multi-select).
 *
 * Actions map onto the same seams the single-item endpoints use:
 *  - `remove`            → `LibraryStore.remove` (local; keeps history/progress like DELETE);
 *  - `mark-read` / `mark-unread` → `MangaDetailStore.setChaptersRead` (the reader's own flag);
 *  - `category-add` / `category-remove` → `CategoryStore.addToCategory/removeFromCategory`.
 */
@Serializable
internal data class WireLibraryBatchRequest(
    val keys: List<String>,
    /** remove | mark-read | mark-unread | category-add | category-remove */
    val action: String,
    /** Required for category-add / category-remove. */
    val categoryId: Long? = null,
)

@Serializable
internal data class WireLibraryBatchResponse(
    val action: String,
    val requested: Int,
    /** Keys whose action applied (idempotent writes count once). */
    val updated: Int,
    /** Keys that were already in the target state, or have no local chapter rows. */
    val skipped: Int,
    /** Chapter rows actually changed by mark-read / mark-unread. */
    val chaptersChanged: Int,
    val failures: List<WireLibraryBatchFailure>,
)
