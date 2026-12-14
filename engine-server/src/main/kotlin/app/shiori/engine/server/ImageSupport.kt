package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.reader.HostPageUrls
import app.shiori.desktop.source.MissingPageUrls
import app.shiori.sourcehost.api.SourceHostException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Image bytes ready to be written to the response, with the content type already resolved. */
internal class ImageBytes(
    val bytes: ByteArray,
    val contentType: String,
)

/**
 * Resolves the two image endpoints' URL forms into bytes.
 *
 * `GET /img/page` takes the **reader page URL** exactly as `/api/reader/pages` returned it, so the
 * Electron client never has to understand the engine's internal schemes:
 *
 *  - `shiori-host://<sourceId>/<percent-encoded page url>` → `host.fetchImage(...)` (the extension
 *    host downloads with the source's own cookies/user-agent);
 *  - `file:` → a downloaded page on disk; only files **inside the engine data directory** are
 *    served (a local HTTP port must not become a generic file-read oracle);
 *  - `shiori-missing://…` → 404 `page_not_downloaded` (offline chapter, page never downloaded);
 *  - `http(s):` → proxied through the host; requires the `source` query parameter.
 *
 * `GET /img/cover` takes `source` + `url`: http(s) goes through the host (same reason), `file:`
 * follows the data-directory rule, `data:` is rejected because it is already self-contained and the
 * client can hand `thumbnailUrl` to `<img>` directly.
 *
 * Nothing is decoded: the engine has no Skiko runtime (T43 §8.7), and the browser decodes the
 * bytes itself — which is also why the response carries a content-derived ETag instead of a
 * decoded-image fingerprint.
 */
internal class ImageResolver(private val engine: ShioriEngine) {

    private val dataRoot: Path = engine.dataDir.toPath().toAbsolutePath().normalize()

    suspend fun page(readerUrl: String, sourceParam: String?): ImageBytes {
        val hostPage = HostPageUrls.parse(readerUrl)
        if (hostPage != null) {
            val (sourceId, pageUrl) = hostPage
            return fetchThroughHost(sourceId, pageUrl)
        }
        if (readerUrl.startsWith(MISSING_SCHEME, ignoreCase = true)) {
            val number = MissingPageUrls.parse(readerUrl)
            throw HttpError(
                404,
                "page_not_downloaded",
                if (number != null) "第 $number 页尚未下载（离线）" else "该页尚未下载（离线）",
            )
        }
        if (readerUrl.startsWith("file:", ignoreCase = true)) return readLocalFile(readerUrl)
        if (isHttp(readerUrl)) {
            val sourceId = sourceParam?.takeIf { it.isNotBlank() }
                ?: throw HttpError(
                    400,
                    "missing_parameter",
                    "http(s) 页面 URL 需要同时给出 source 参数（源 id）",
                )
            return fetchThroughHost(sourceId, readerUrl)
        }
        throw HttpError(400, "unsupported_image_url", "不支持的页面 URL：$readerUrl")
    }

    suspend fun cover(sourceId: String, coverUrl: String): ImageBytes {
        if (isHttp(coverUrl)) return fetchThroughHost(sourceId, coverUrl)
        if (coverUrl.startsWith("file:", ignoreCase = true)) return readLocalFile(coverUrl)
        if (coverUrl.startsWith("data:", ignoreCase = true)) {
            throw HttpError(
                400,
                "unsupported_cover_scheme",
                "data: 封面由客户端直接交给 <img>，不经过引擎代理",
            )
        }
        throw HttpError(400, "unsupported_cover_scheme", "不支持的封面 URL：$coverUrl")
    }

    private suspend fun fetchThroughHost(sourceId: String, url: String): ImageBytes {
        val payload = try {
            engine.host.fetchImage(sourceId, url)
        } catch (e: SourceHostException) {
            throw HttpError(502, "host_error", e.message ?: "扩展宿主取图失败")
        }
        if (payload.bytes.isEmpty()) throw HttpError(502, "empty_image", "扩展宿主返回了空图片：$url")
        return ImageBytes(
            bytes = payload.bytes,
            contentType = ImageProbe.contentType(payload.bytes, payload.contentType, url),
        )
    }

    private fun readLocalFile(fileUrl: String): ImageBytes {
        val path = runCatching { Paths.get(URI(fileUrl)) }.getOrNull()
            ?: throw HttpError(400, "unsupported_image_url", "无法解析本地图片路径：$fileUrl")
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.startsWith(dataRoot)) {
            throw HttpError(
                403,
                "file_outside_data_dir",
                "只允许读取引擎数据目录内的本地图片：$normalized",
            )
        }
        if (!Files.isRegularFile(normalized)) {
            throw HttpError(404, "page_file_missing", "本地页图不存在：$normalized")
        }
        val size = runCatching { Files.size(normalized) }.getOrDefault(0L)
        if (size <= 0L) throw HttpError(404, "page_file_missing", "本地页图为空文件：$normalized")
        if (size > MAX_LOCAL_IMAGE_BYTES) {
            throw HttpError(413, "payload_too_large", "本地页图超过 $MAX_LOCAL_IMAGE_BYTES 字节：$normalized")
        }
        val bytes = Files.readAllBytes(normalized)
        return ImageBytes(bytes, ImageProbe.contentType(bytes, hint = null, url = normalized.fileName.toString()))
    }

    private fun isHttp(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private companion object {
        const val MISSING_SCHEME = "shiori-missing:"
        const val MAX_LOCAL_IMAGE_BYTES = 64L * 1024 * 1024
    }
}

/** Content-type sniffing + strong ETag computation for image responses. */
internal object ImageProbe {

    /** The host's `Content-Type` when it is an image, else magic bytes, else the URL extension. */
    fun contentType(bytes: ByteArray, hint: String?, url: String?): String {
        hint?.substringBefore(';')?.trim()
            ?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?.let { return it.lowercase() }
        magicType(bytes)?.let { return it }
        return extensionType(url) ?: "application/octet-stream"
    }

    /** Strong ETag: `"<32 hex chars of SHA-256>"`, content-derived so a change changes the tag. */
    fun etag(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.take(16).joinToString("") { "%02x".format(it) }
        return "\"$hex\""
    }

    /** `If-None-Match` matching: exact tag, weak form `W/"…"`, a list, or `*`. */
    fun matchesIfNoneMatch(header: String?, etag: String): Boolean {
        if (header.isNullOrBlank()) return false
        return header.split(',').any { candidate ->
            val trimmed = candidate.trim()
            trimmed == "*" || trimmed == etag || trimmed == "W/$etag"
        }
    }

    private fun magicType(bytes: ByteArray): String? {
        fun at(index: Int): Int = bytes[index].toInt() and 0xFF
        return when {
            bytes.size >= 8 &&
                at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 &&
                at(4) == 0x0D && at(5) == 0x0A && at(6) == 0x1A && at(7) == 0x0A -> "image/png"

            bytes.size >= 3 && at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "image/jpeg"

            bytes.size >= 6 &&
                at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38 -> "image/gif"

            bytes.size >= 12 &&
                at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 &&
                at(8) == 0x57 && at(9) == 0x45 && at(10) == 0x42 && at(11) == 0x50 -> "image/webp"

            bytes.size >= 2 && at(0) == 0x42 && at(1) == 0x4D -> "image/bmp"

            else -> null
        }
    }

    private fun extensionType(url: String?): String? {
        val path = url?.substringBefore('?')?.lowercase() ?: return null
        return when {
            path.endsWith(".png") -> "image/png"
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".bmp") -> "image/bmp"
            path.endsWith(".avif") -> "image/avif"
            else -> null
        }
    }
}
