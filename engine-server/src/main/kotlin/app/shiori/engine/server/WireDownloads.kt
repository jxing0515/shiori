package app.shiori.engine.server

import app.shiori.ui.data.Downloads
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.DownloadStateUi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Download queue over the existing engine downloader (upstream `DownloadService` parity).
 *
 * The downloader, its persistence, offline page source and disk aggregation already exist in
 * `:data` + `:engine-core`; these DTOs are the missing HTTP face, so the Electron UI stops saying
 * "downloads are unsupported".
 */
@Serializable
internal data class WireDownloadItem(
    val chapterId: Long,
    val mangaId: Long,
    val sourceId: Long,
    val mangaTitle: String,
    val chapterName: String,
    /** `QUEUING` | `DOWNLOADING` | `COMPLETED` | `ERROR` | `CANCELED` */
    val state: String,
    val downloadedPages: Int,
    val totalPages: Int,
    val errorKind: String? = null,
    val errorMessage: String? = null,
)

@Serializable
internal data class WireDownloadedChapter(
    val chapterId: Long,
    val chapterName: String,
    val pageCount: Int,
    val bytes: Long,
)

@Serializable
internal data class WireDownloadedManga(
    val mangaId: Long,
    val title: String,
    val totalBytes: Long,
    val chapters: List<WireDownloadedChapter>,
)

@Serializable
internal data class WireDownloadedLibrary(
    val chapterCount: Int,
    val totalBytes: Long,
    val groups: List<WireDownloadedManga>,
)

@Serializable
internal data class WireDownloadsResponse(
    val paused: Boolean,
    val concurrency: Int,
    val total: Int,
    val active: Int,
    val queuing: Int,
    val downloading: Int,
    val completed: Int,
    val errors: Int,
    val canceled: Int,
    val totalPages: Int,
    val downloadedPages: Int,
    val items: List<WireDownloadItem>,
    val downloaded: WireDownloadedLibrary,
)

@Serializable
internal data class WireDownloadEnqueueResponse(
    /** `true` when a new chapter was queued; `false` when it was already downloaded or queued. */
    val queued: Boolean,
    val downloads: WireDownloadsResponse,
)

@Serializable
internal data class WireDownloadEnqueueRequest(
    val sourceId: String,
    val mangaUrl: String,
    val chapterUrl: String,
)

@Serializable
internal data class WireDownloadActionRequest(
    /** pause | resume | cancel | retry | remove | cancel-all | remove-completed */
    val action: String,
    /** Per-chapter actions require it; queue-wide actions ignore it. */
    val chapterId: Long? = null,
)

@Serializable
internal data class WireDownloadStatus(
    /** URLs of chapters of one manga that are fully downloaded and readable offline. */
    val chapterUrls: List<String>,
)

internal fun DownloadQueueState.toWire(): WireDownloadsResponse = WireDownloadsResponse(
    paused = paused,
    concurrency = concurrency,
    total = total,
    active = active,
    queuing = queuing,
    downloading = downloading,
    completed = completed,
    errors = errors,
    canceled = canceled,
    totalPages = totalPages,
    downloadedPages = downloadedPages,
    items = items.map { item ->
        WireDownloadItem(
            chapterId = item.chapterId,
            mangaId = item.mangaId,
            sourceId = item.sourceId,
            mangaTitle = item.mangaTitle,
            chapterName = item.chapterName,
            state = when (item.state) {
                DownloadStateUi.QUEUING -> "QUEUING"
                DownloadStateUi.DOWNLOADING -> "DOWNLOADING"
                DownloadStateUi.COMPLETED -> "COMPLETED"
                DownloadStateUi.ERROR -> "ERROR"
                DownloadStateUi.CANCELED -> "CANCELED"
            },
            downloadedPages = item.downloadedPages,
            totalPages = item.totalPages,
            errorKind = item.errorKind,
            errorMessage = item.errorMessage,
        )
    },
    downloaded = WireDownloadedLibrary(
        chapterCount = downloaded.chapterCount,
        totalBytes = downloaded.totalBytes,
        groups = downloaded.groups.map { group ->
            WireDownloadedManga(
                mangaId = group.mangaId,
                title = group.mangaTitle,
                totalBytes = group.totalBytes,
                chapters = group.chapters.map { chapter ->
                    WireDownloadedChapter(
                        chapterId = chapter.chapterId,
                        chapterName = chapter.chapterName,
                        pageCount = chapter.pageCount,
                        bytes = chapter.bytes,
                    )
                },
            )
        },
    ),
)

/** The queue states that keep changing without a new request; the client polls only while true. */
internal fun DownloadQueueState.hasActiveWork(): Boolean = active > 0

internal fun decodeDownloadEnqueueRequest(body: String): WireDownloadEnqueueRequest =
    decodeBody(body, WireDownloadEnqueueRequest.serializer(), "sourceId / mangaUrl / chapterUrl")

internal fun decodeDownloadActionRequest(body: String): WireDownloadActionRequest =
    decodeBody(body, WireDownloadActionRequest.serializer(), "action[, chapterId]")

private fun <T> decodeBody(
    body: String,
    serializer: kotlinx.serialization.DeserializationStrategy<T>,
    fields: String,
): T {
    val element = try {
        Json.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体不是合法 JSON：${e.message}")
    }
    val obj = element as? JsonObject
        ?: throw HttpError(400, "invalid_json", "请求体应为 JSON 对象（$fields）")
    return try {
        WireJson.decodeFromJsonElement(serializer, obj)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_json", "请求体字段无效（$fields）：${e.message}")
    }
}
