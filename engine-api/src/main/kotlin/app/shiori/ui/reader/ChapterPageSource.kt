package app.shiori.ui.reader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Chapter page supply seam (the "取图" point handed to T6).
 *
 * The reader never downloads anything itself: it asks this interface for the ordered page list
 * of one chapter and then hands each page URL to Coil. Today [app.shiori.desktop] supplies
 * [app.shiori.desktop.reader.FixtureChapterPageSource] (locally generated PNGs) so the whole
 * interaction model can be exercised without the extension host. T6 implements the same
 * interface on top of the extension host (`PAGE_LIST` / image bytes) and swaps the binding in
 * `Main.kt`; nothing in the reader changes.
 *
 * Contract:
 *  - pages are returned in reading order (index 0 = the page that opens first);
 *  - a chapter with no pages returns an empty list (the reader shows that instead of crashing);
 *  - failures throw; the reader renders an inline error with a retry action.
 */
interface ChapterPageSource {
    /** Short human description of where pages come from (shown in the reader HUD). */
    val description: String

    /** True while this is the local fixture implementation rather than a real source. */
    val isDemo: Boolean

    suspend fun pages(sourceId: String, mangaUrl: String, chapterUrl: String): List<ReaderPage>

    companion object {
        /** Used by previews / tests that do not render images. */
        val Empty: ChapterPageSource = object : ChapterPageSource {
            override val description: String = "未接入页面来源"
            override val isDemo: Boolean = true
            override suspend fun pages(sourceId: String, mangaUrl: String, chapterUrl: String) =
                emptyList<ReaderPage>()
        }
    }
}

/**
 * Reading-progress seam.
 *
 * The desktop implementation writes through Komikku's own repositories
 * (`ChapterRepository.update(ChapterUpdate(lastPageRead, read))` and
 * `HistoryRepository.upsertHistory`), so progress lives in the same SQLDelight database as the
 * library — no second store is invented in the UI layer. Mode/direction/zoom go through
 * [saveSettings] (desktop: `JvmPreferenceStore`).
 */
interface ReaderProgressStore {
    suspend fun loadProgress(sourceId: String, mangaUrl: String, chapterUrl: String): ReaderProgress?

    suspend fun saveProgress(progress: ReaderProgress)

    suspend fun loadSettings(): ReaderSettings

    suspend fun saveSettings(settings: ReaderSettings)
}

/** Default store for previews and screens that run without the data layer. */
class InMemoryReaderProgressStore : ReaderProgressStore {
    private val progress = MutableStateFlow<Map<String, ReaderProgress>>(emptyMap())
    private val settings = MutableStateFlow(ReaderSettings())

    override suspend fun loadProgress(sourceId: String, mangaUrl: String, chapterUrl: String): ReaderProgress? =
        progress.value[key(sourceId, mangaUrl, chapterUrl)]

    override suspend fun saveProgress(progress: ReaderProgress) {
        this.progress.update { it + (key(progress.sourceId, progress.mangaUrl, progress.chapterUrl) to progress) }
    }

    override suspend fun loadSettings(): ReaderSettings = settings.value

    override suspend fun saveSettings(settings: ReaderSettings) {
        this.settings.value = settings
    }

    private fun key(sourceId: String, mangaUrl: String, chapterUrl: String) =
        "$sourceId\u0000$mangaUrl\u0000$chapterUrl"
}
