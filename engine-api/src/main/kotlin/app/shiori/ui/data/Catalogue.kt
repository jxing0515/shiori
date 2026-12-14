package app.shiori.ui.data

import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import kotlinx.coroutines.flow.StateFlow

/**
 * The single seam between the UI and whatever supplies manga data.
 *
 * M1 ships [DemoCatalogue] (in-memory). When T2's source host and T3's domain/data layer are
 * ready, T6 writes one adapter (CatalogueSource -> Catalogue) and swaps the binding in `Main.kt`.
 * Nothing in `app.shiori.ui.screens` imports domain/source-api, so the screens do not change.
 *
 * Contract:
 *  - suspend functions may block on I/O; callers show per-screen loading state;
 *  - failures are reported as [CatalogueException] (or any Exception) and rendered as an
 *    inline error + retry, never as a crash;
 *  - pages are 1-based.
 */
interface Catalogue {
    /**
     * Short human description of where the data comes from (About screen / diagnostics).
     */
    val description: String

    /** True while this catalogue is a stand-in (demo) implementation. */
    val isDemo: Boolean

    /**
     * Plain status lines for catalogues that have nothing richer than strings.
     *
     * T30: the extension-host path does not use this anymore — its browse surface is one summary
     * line and the details come from [CatalogueDiagnostics]. The default stays so demo/test
     * catalogues and any simple adapter keep working, and the browse screen still renders these
     * lines when the catalogue does not implement [CatalogueDiagnostics].
     */
    val notices: List<String> get() = emptyList()

    suspend fun sources(): List<SourceRef>

    suspend fun popular(sourceId: String, page: Int = 1): CataloguePage

    suspend fun latest(sourceId: String, page: Int = 1): CataloguePage

    suspend fun search(sourceId: String, query: String, page: Int = 1): CataloguePage

    suspend fun details(sourceId: String, mangaUrl: String): MangaDetails

    suspend fun page(sourceId: String, order: BrowseOrder, page: Int): CataloguePage = when (order) {
        BrowseOrder.POPULAR -> popular(sourceId, page)
        BrowseOrder.LATEST -> latest(sourceId, page)
    }
}

class CatalogueException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Library ("书架") storage seam. M1: in-memory. M3+: backed by the JVM data layer
 * (SQLDelight/JDBC) through an adapter — the UI only needs a flow of entries plus add/remove.
 */
interface LibraryStore {
    val entries: StateFlow<List<MangaSummary>>

    fun contains(sourceId: String, mangaUrl: String): Boolean

    suspend fun add(manga: MangaSummary)

    suspend fun remove(sourceId: String, mangaUrl: String)

    /**
     * T33: 刷新书架 — re-reads the shelf from its source. The SQL-backed store re-queries the
     * database (a real refresh after the panel's "刷新书架"); the demo store is already live and
     * keeps it a no-op. Default so existing fakes do not need a new method.
     */
    suspend fun refresh() = Unit

    /**
     * T35: 仅限已下载内容 (upstream `BasePreferences.downloadedOnly()`).
     *
     * The filter belongs to the data layer, not the screen: while it is on, [entries] exposes only
     * manga with at least one downloaded chapter, and `contains`/`add`/`remove` keep operating on
     * the whole shelf. The app shell forwards the persisted switch here on every change (and once
     * at startup), so the shelf shown after a restart already honours it.
     */
    suspend fun setDownloadedOnly(enabled: Boolean) = Unit

    /** Returns true when the manga ended up in the library. */
    suspend fun toggle(manga: MangaSummary): Boolean {
        return if (contains(manga.sourceId, manga.url)) {
            remove(manga.sourceId, manga.url)
            false
        } else {
            add(manga)
            true
        }
    }
}
