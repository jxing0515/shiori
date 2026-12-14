package app.shiori.desktop.reader

import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.ExtensionDiagnostics
import app.shiori.ui.model.MangaDetails

/**
 * Wraps whatever [Catalogue] supplies the screens and adds the persisted reading state.
 *
 * Rationale: T4 screens talk to `Catalogue`, T3 owns persistence. Rather than teaching the
 * screens about the database (or letting the demo catalogue fake progress), this decorator syncs
 * the manga/chapters into the Shiori database and reads back read flags + page positions, so the
 * detail screen's 继续阅读 action and the chapter rows reflect what the reader actually saved.
 *
 * T6 keeps this decorator: a real `SourceHostCatalogue` produces the same [MangaDetails], so the
 * only change is which catalogue instance `Main.kt` hands to [app.shiori.ui.ShioriApp].
 *
 * T30: the decorator also forwards [CatalogueDiagnostics] so 设置 → 高级 → 扩展诊断 still sees
 * the extension host's details through the wrapper. A wrapped catalogue without diagnostics
 * (demo/test) answers null and the page says so.
 */
class ProgressAwareCatalogue(
    private val delegate: Catalogue,
    private val bridge: ReaderDataBridge,
) : Catalogue by delegate, CatalogueDiagnostics {

    override val diagnostics: ExtensionDiagnostics?
        get() = (delegate as? CatalogueDiagnostics)?.diagnostics

    override suspend fun refreshDiagnostics(): ExtensionDiagnostics? =
        (delegate as? CatalogueDiagnostics)?.refreshDiagnostics()

    override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
        bridge.decorate(delegate.details(sourceId, mangaUrl))
}
