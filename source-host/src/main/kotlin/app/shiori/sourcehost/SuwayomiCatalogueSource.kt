package app.shiori.sourcehost

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy

/**
 * Komikku `CatalogueSource` implemented on top of the extension host.
 *
 * This is the adapter the whole task exists for: upper layers keep programming against
 * Komikku's source contract (`getPopularManga` / `getLatestUpdates` / `getSearchManga` /
 * `getMangaUpdate` / `getPageList`) and this class translates each call into a
 * [SourceHostApi] request. It never mentions Suwayomi or GraphQL.
 *
 * Only the suspend APIs are overridden; the deprecated Rx `fetch*` entry points stay
 * unsupported on purpose (the desktop never calls them).
 */
class SuwayomiCatalogueSource(
    private val host: SourceHostApi,
    val source: SourceDto,
) : CatalogueSource {

    override val id: Long = source.id.toLongOrNull()
        ?: throw IllegalArgumentException("Host source id is not numeric: ${source.id}")

    override val name: String = source.displayName.ifBlank { source.name }

    override val lang: String = source.lang

    override val supportsLatest: Boolean = source.supportsLatest

    override suspend fun getPopularManga(page: Int): MangasPage =
        host.popular(source.id, page).toMangasPage()

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        host.latest(source.id, page).toMangasPage()

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        // Filters are reserved: the desktop first release does not serialize Komikku's
        // Filter tree into Suwayomi's GraphQL filter list (see docs/guides/EXTENSION_HOST.md).
        return host.search(source.id, query, filters, page).toMangasPage()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val updatedManga = if (fetchDetails) {
            host.mangaDetails(source.id, manga.url).toSManga()
        } else {
            manga
        }
        val updatedChapters = if (fetchChapters) {
            host.chapterList(source.id, manga.url).map { it.toSChapter() }
        } else {
            chapters
        }
        return SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> =
        host.pageList(source.id, chapter.url).map { it.toPage() }

    override fun toString(): String = "SuwayomiCatalogueSource($name, id=$id, lang=$lang)"
}

/** DTO → Komikku model mapping. Kept in one place so the adapter has a single boundary. */
internal fun MangaPageDto.toMangasPage(): MangasPage =
    MangasPage(mangas = mangas.map { it.toSManga() }, hasNextPage = hasNextPage)

internal fun MangaDto.toSManga(): SManga = SManga.create().apply {
    url = this@toSManga.url
    title = this@toSManga.title
    artist = this@toSManga.artist
    author = this@toSManga.author
    description = this@toSManga.description
    genre = this@toSManga.genre.takeIf { it.isNotEmpty() }?.joinToString(", ")
    status = statusCodeOf(this@toSManga.status)
    thumbnail_url = this@toSManga.thumbnailUrl
    initialized = this@toSManga.initialized
    update_strategy = updateStrategyOf(this@toSManga.updateStrategy)
}

internal fun ChapterDto.toSChapter(): SChapter = SChapter.create().apply {
    name = this@toSChapter.name
    url = this@toSChapter.url
    date_upload = this@toSChapter.dateUpload
    chapter_number = this@toSChapter.chapterNumber
    scanlator = this@toSChapter.scanlator
}

internal fun PageDto.toPage(): Page = Page(
    index = index,
    url = url,
    imageUrl = imageUrl,
)

private fun statusCodeOf(raw: String): Int = when (raw.uppercase()) {
    "ONGOING" -> SManga.ONGOING
    "COMPLETED" -> SManga.COMPLETED
    "LICENSED" -> SManga.LICENSED
    "PUBLISHING_FINISHED" -> SManga.PUBLISHING_FINISHED
    "CANCELLED" -> SManga.CANCELLED
    "ON_HIATUS" -> SManga.ON_HIATUS
    else -> SManga.UNKNOWN
}

private fun updateStrategyOf(raw: String?): UpdateStrategy =
    runCatching { UpdateStrategy.valueOf(raw ?: UpdateStrategy.ALWAYS_UPDATE.name) }
        .getOrDefault(UpdateStrategy.ALWAYS_UPDATE)
