package app.shiori.sourcehost.ipc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

/** A request frame: one JSON header, no binary body. */
data class WireRequest(
    val id: Long,
    val method: String,
    val params: JsonObject = JsonObject(emptyMap()),
)

/**
 * A response frame.
 *
 * `binary = true` means a raw byte payload follows the header frame. Image bytes are sent this way
 * instead of base64: a reader page is ~549 KB, so base64 would add ~33% plus encode/decode work on
 * both sides, and temp-file exchange would add disk I/O, cleanup and path trust issues. Raw bytes on
 * the same pipe is one channel, constant overhead, no files.
 */
data class WireResponse(
    val id: Long,
    val ok: Boolean,
    val result: JsonElement? = null,
    val errorType: String? = null,
    val error: String? = null,
    val binary: Boolean = false,
)

class WireProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Length-prefixed framing over a pipe:
 *
 * ```
 * request  = u32 headerLength | headerUtf8
 * response = u32 headerLength | headerUtf8 | [u32 binaryLength | binaryBytes]
 * ```
 *
 * The binary part exists only when the header says `binary: true`.
 */
object WireFrames {

    private const val MAX_HEADER_BYTES = 8 * 1024 * 1024
    private const val MAX_BINARY_BYTES = 64 * 1024 * 1024

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun writeRequest(out: DataOutputStream, request: WireRequest) {
        val header = buildJsonObject {
            put("id", request.id)
            put("method", request.method)
            put("params", request.params)
        }
        writeHeader(out, header)
    }

    /** Returns null on a clean EOF (the host process exited). */
    fun readRequest(input: DataInputStream): WireRequest? {
        val header = readHeader(input) ?: return null
        val id = header["id"]?.jsonPrimitive?.long
            ?: throw WireProtocolException("request without id: $header")
        val method = header["method"]?.jsonPrimitive?.contentOrNullSafe()
            ?: throw WireProtocolException("request without method: $header")
        val params = header["params"] as? JsonObject ?: JsonObject(emptyMap())
        return WireRequest(id, method, params)
    }

    fun writeResponse(
        out: DataOutputStream,
        response: WireResponse,
        binary: ByteArray? = null,
    ) {
        val header = buildJsonObject {
            put("id", response.id)
            put("ok", response.ok)
            response.result?.let { put("result", it) }
            response.errorType?.let { put("errorType", it) }
            response.error?.let { put("error", it) }
            put("binary", binary != null)
        }
        writeHeader(out, header)
        if (binary != null) {
            out.writeInt(binary.size)
            out.write(binary)
            out.flush()
        }
    }

    /** Returns null on a clean EOF. The binary payload (if any) is returned alongside. */
    fun readResponse(input: DataInputStream): Pair<WireResponse, ByteArray?>? {
        val header = readHeader(input) ?: return null
        val id = header["id"]?.jsonPrimitive?.long
            ?: throw WireProtocolException("response without id: $header")
        val ok = header["ok"]?.jsonPrimitive?.content?.toBoolean() ?: false
        val binary = header["binary"]?.jsonPrimitive?.content?.toBoolean() ?: false
        val response = WireResponse(
            id = id,
            ok = ok,
            result = header["result"],
            errorType = header["errorType"]?.jsonPrimitive?.contentOrNullSafe(),
            error = header["error"]?.jsonPrimitive?.contentOrNullSafe(),
            binary = binary,
        )
        if (!binary) return response to null

        val length = try {
            input.readInt()
        } catch (e: EOFException) {
            throw WireProtocolException("response $id announced a binary payload but the pipe closed", e)
        }
        if (length < 0 || length > MAX_BINARY_BYTES) {
            throw WireProtocolException("invalid binary payload length: $length")
        }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return response to bytes
    }

    private fun writeHeader(out: DataOutputStream, header: JsonObject) {
        val bytes = json.encodeToString(JsonObject.serializer(), header).toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun readHeader(input: DataInputStream): JsonObject? {
        val length = try {
            input.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (length <= 0 || length > MAX_HEADER_BYTES) {
            throw WireProtocolException("invalid header length: $length")
        }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        val element = runCatching {
            json.parseToJsonElement(String(bytes, Charsets.UTF_8))
        }.getOrElse { throw WireProtocolException("header is not valid JSON", it) }
        return element as? JsonObject
            ?: throw WireProtocolException("header is not a JSON object")
    }

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
        if (this is kotlinx.serialization.json.JsonNull) null else content
}
