package app.shiori.ui.data

import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory library ("书架") used until the JVM data layer (T3) is wired.
 *
 * Same seam as [LibraryStore] that the SQLDelight-backed store will implement; the acceptance
 * flow can add a manga to the shelf and see it survive navigation to the library tab.
 *
 * T35: the 仅限已下载内容 switch is applied here as well, on the same rule as the SQL store
 * (`downloadCount > 0`), so previews/tests show the real filter behaviour instead of a fake one.
 */
class DemoLibraryStore(
    initial: List<MangaSummary> = emptyList(),
) : LibraryStore {

    /** The whole shelf, independent of the current filter. */
    private val all = MutableStateFlow(initial.map { it.copy(inLibrary = true) })

    private val state = MutableStateFlow(all.value)

    private var downloadedOnly = false

    override val entries: StateFlow<List<MangaSummary>> = state.asStateFlow()

    override fun contains(sourceId: String, mangaUrl: String): Boolean =
        all.value.any { it.sourceId == sourceId && it.url == mangaUrl }

    override suspend fun add(manga: MangaSummary) {
        all.update { current ->
            if (current.any { it.sourceId == manga.sourceId && it.url == manga.url }) {
                current
            } else {
                current + manga.copy(inLibrary = true)
            }
        }
        publish()
    }

    override suspend fun remove(sourceId: String, mangaUrl: String) {
        all.update { current -> current.filterNot { it.sourceId == sourceId && it.url == mangaUrl } }
        publish()
    }

    override suspend fun refresh() = publish()

    override suspend fun setDownloadedOnly(enabled: Boolean) {
        downloadedOnly = enabled
        publish()
    }

    private fun publish() {
        state.value = if (downloadedOnly) {
            all.value.filter { it.downloadCount > 0 }
        } else {
            all.value
        }
    }
}
