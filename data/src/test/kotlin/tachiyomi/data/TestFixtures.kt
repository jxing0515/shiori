package tachiyomi.data

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.SourceDto
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File
import java.nio.file.Files

/**
 * Shared fixtures for the T11 data-layer tests (updates + statistics).
 *
 * They use the real SQLDelight/JDBC database through [ShioriDataLayer] — the point of the tests
 * is that counters and chapter rows come from SQLite, not from in-memory fakes.
 */
object TestFixtures {

    /**
     * `Manga`/`MangaCover` resolve custom manga edits through Injekt at construction time.
     * Registering twice (other test classes do it too) must not fail the run.
     */
    fun ensureInjekt() {
        runCatching {
            Injekt.addSingletonFactory {
                GetCustomMangaInfo(
                    CustomMangaRepositoryImpl(Files.createTempDirectory("shiori-edits").toFile()),
                )
            }
        }
    }

    fun openDataLayer(dataDir: File): ShioriDataLayer =
        ShioriDataLayer.open(dataDir).also { it.registerInjekt() }

    fun manga(
        url: String,
        source: Long = 1L,
        favorite: Boolean = true,
        title: String = "Test Manga",
    ) = Manga(
        id = -1,
        source = source,
        favorite = favorite,
        lastUpdate = 0,
        nextUpdate = 0,
        fetchInterval = 0,
        dateAdded = 1_700_000_000_000,
        viewerFlags = 0,
        chapterFlags = 0,
        coverLastModified = 0,
        url = url,
        ogTitle = title,
        ogArtist = null,
        ogAuthor = "Test Author",
        ogThumbnailUrl = null,
        ogDescription = null,
        ogGenre = listOf("Action"),
        ogStatus = 0,
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = 0,
        favoriteModifiedAt = null,
        version = 0,
        notes = "",
        memo = JsonObject.EMPTY,
    )

    fun chapter(
        mangaId: Long,
        url: String,
        name: String = "Chapter 1",
        number: Double = 1.0,
        read: Boolean = false,
        bookmark: Boolean = false,
        pageRead: Long = 0,
        scanlator: String? = null,
    ) = Chapter(
        id = -1,
        mangaId = mangaId,
        read = read,
        bookmark = bookmark,
        lastPageRead = pageRead,
        dateFetch = 0,
        sourceOrder = 0,
        url = url,
        name = name,
        dateUpload = 0,
        chapterNumber = number,
        scanlator = scanlator,
        lastModifiedAt = 0,
        version = 0,
        memo = JsonObject.EMPTY,
    )

    fun sourceDto(id: String, name: String = "Source $id") = SourceDto(
        id = id,
        name = name,
        displayName = name,
        lang = "en",
        supportsLatest = true,
        contentWarning = "SAFE",
        isConfigurable = false,
        iconUrl = null,
        extensionName = "Test extension",
        extensionPackage = "eu.kanade.test.extension",
        extensionVersion = "1.0",
    )

    fun mangaDto(
        sourceId: String,
        url: String,
        title: String = "Test Manga",
    ) = MangaDto(
        id = url.hashCode(),
        sourceId = sourceId,
        url = url,
        title = title,
        artist = null,
        author = "Test Author",
        description = null,
        genre = listOf("Action"),
        status = "ONGOING",
        thumbnailUrl = null,
        initialized = true,
        updateStrategy = "ALWAYS_UPDATE",
    )

    fun chapterDto(
        url: String,
        name: String = "Chapter 1",
        number: Float = -1f,
        scanlator: String? = null,
        dateUpload: Long = 0,
    ) = ChapterDto(
        id = url.hashCode(),
        name = name,
        url = url,
        chapterNumber = number,
        scanlator = scanlator,
        dateUpload = dateUpload,
        pageCount = 10,
    )

    fun pageDto(index: Int, url: String, chapterId: Int = 0) = app.shiori.sourcehost.api.PageDto(
        index = index,
        url = url,
        imageUrl = url,
        chapterId = chapterId,
    )

    fun downloadChapter(manga: Manga, chapter: Chapter) = tachiyomi.data.download.DownloadChapter(
        chapterId = chapter.id,
        mangaId = manga.id,
        sourceId = manga.source,
        chapterUrl = chapter.url,
        chapterName = chapter.name,
        mangaTitle = manga.title,
    )
}
