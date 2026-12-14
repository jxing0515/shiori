package app.shiori.engine.server

import com.sun.net.httpserver.HttpExchange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.encodeToString
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8

/**
 * JSON configuration of the wire protocol.
 *
 * `encodeDefaults = true` keeps every documented field in the response even when it equals the
 * Kotlin default (a missing field and a null field mean different things to a TypeScript client);
 * `ignoreUnknownKeys = true` lets a newer client send extra fields without a 400.
 */
internal val WireJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * One failed request. Rendered as `{"code": "...", "message": "..."}` — the single error shape of
 * this protocol; the `code` is stable for client branching, the `message` is Chinese display text.
 */
internal class HttpError(
    val status: Int,
    val code: String,
    override val message: String,
) : RuntimeException(message)

/** Small helpers shared by the router; every response goes through here. */
internal object Http {

    /** Requests are same-machine only (127.0.0.1), so a wildcard origin is safe; no cookies. */
    private const val CORS_ORIGIN = "*"

    /** JSON request bodies are two short fields; anything bigger is a client error. */
    const val MAX_JSON_BODY_BYTES: Int = 64 * 1024

    /** Headers added before anything else, including on error responses (CORS readable then). */
    fun prepare(exchange: HttpExchange) {
        exchange.responseHeaders.set("Access-Control-Allow-Origin", CORS_ORIGIN)
        exchange.responseHeaders.set("Access-Control-Expose-Headers", "ETag, Content-Length")
    }

    fun sendPreflight(exchange: HttpExchange) {
        // T53: DELETE is part of the protocol (`DELETE /api/library/{key}`); the renderer's fetch
        // preflight fails before the request is sent if the method is not listed here.
        // T55: PUT is the progress write (`PUT /api/reader/progress`).
        // T57: PATCH renames categories / moves sort tags; PUT also updates settings and
        // extension preferences.
        exchange.responseHeaders.set(
            "Access-Control-Allow-Methods",
            "GET, POST, PUT, PATCH, DELETE, OPTIONS",
        )
        exchange.responseHeaders.set(
            "Access-Control-Allow-Headers",
            "Authorization, Content-Type, If-None-Match",
        )
        exchange.responseHeaders.set("Access-Control-Max-Age", "600")
        exchange.sendResponseHeaders(204, -1)
    }

    fun sendJson(exchange: HttpExchange, status: Int, body: JsonElement) {
        sendJsonText(exchange, status, body.toString())
    }

    inline fun <reified T> sendSerializable(exchange: HttpExchange, status: Int, value: T) {
        sendJsonText(exchange, status, WireJson.encodeToString(value))
    }

    fun sendJsonText(exchange: HttpExchange, status: Int, text: String) {
        val bytes = text.toByteArray(UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    fun sendError(exchange: HttpExchange, status: Int, code: String, message: String) {
        if (status == 401) exchange.responseHeaders.set("WWW-Authenticate", "Bearer")
        sendJson(
            exchange,
            status,
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }

    fun sendBytes(
        exchange: HttpExchange,
        status: Int,
        bytes: ByteArray,
        contentType: String,
        etag: String,
    ) {
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.responseHeaders.set("ETag", etag)
        // Images are content-addressed by ETag; let the renderer reuse them for a minute without
        // a revalidation round trip (page images do not change at the same URL in practice).
        exchange.responseHeaders.set("Cache-Control", "private, max-age=60")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    fun sendNotModified(exchange: HttpExchange, etag: String) {
        exchange.responseHeaders.set("ETag", etag)
        exchange.responseHeaders.set("Cache-Control", "private, max-age=60")
        exchange.sendResponseHeaders(304, -1)
    }

    fun readJsonBody(exchange: HttpExchange): String {
        val bytes = exchange.requestBody.readNBytes(MAX_JSON_BODY_BYTES + 1)
        if (bytes.size > MAX_JSON_BODY_BYTES) {
            throw HttpError(413, "payload_too_large", "请求体超过 $MAX_JSON_BODY_BYTES 字节")
        }
        if (bytes.isEmpty()) throw HttpError(400, "invalid_json", "请求体为空，应为 JSON 对象")
        return String(bytes, UTF_8)
    }

    /** Decoded query parameters; malformed percent-encoding is a 400 [HttpError]. */
    fun queryParams(uri: URI): Map<String, String> {
        val raw = uri.rawQuery?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        val params = LinkedHashMap<String, String>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val separator = part.indexOf('=')
            val key = if (separator < 0) part else part.substring(0, separator)
            val value = if (separator < 0) "" else part.substring(separator + 1)
            params[decode(key)] = decode(value)
        }
        return params
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, UTF_8)
    } catch (e: IllegalArgumentException) {
        throw HttpError(400, "invalid_query", "查询参数编码无效：$value")
    }
}
