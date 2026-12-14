package app.shiori.sourcehost.suwayomi

import app.shiori.sourcehost.api.SourceHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Minimal, dependency-free GraphQL client for Suwayomi-Server's `/api/graphql` endpoint.
 *
 * Deliberately not a code generator: the host adapter uses a handful of queries, and the
 * protocol is internal to this module. Every response is validated (`data` present, no
 * `errors`) and mapped to a [SourceHostException] with the server's message, so upper layers
 * never see GraphQL vocabulary.
 */
internal class SuwayomiClient(
    baseUrl: String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    val baseUrl: String = baseUrl.trimEnd('/')

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    suspend fun graphql(query: String, variables: Map<String, JsonElement> = emptyMap()): JsonObject =
        withContext(Dispatchers.IO) {
            val payload = kotlinx.serialization.json.buildJsonObject {
                put("query", JsonPrimitive(query))
                if (variables.isNotEmpty()) {
                    put(
                        "variables",
                        JsonObject(variables.filterValues { it !is JsonNull }),
                    )
                }
            }

            val request = Request.Builder()
                .url("$baseUrl/api/graphql")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()

            val body = try {
                httpClient.newCall(request).execute().use { response ->
                    val text = response.body.string()
                    if (!response.isSuccessful) {
                        throw SourceHostException(
                            "GraphQL request failed: HTTP ${response.code} ${response.message}: ${text.take(500)}",
                        )
                    }
                    text
                }
            } catch (e: IOException) {
                throw SourceHostException("Cannot reach Suwayomi at $baseUrl: ${e.message}", e)
            }

            val root = try {
                json.parseToJsonElement(body).jsonObject
            } catch (e: Exception) {
                throw SourceHostException("Invalid GraphQL response: ${body.take(500)}", e)
            }

            val errors = (root["errors"] as? JsonArray)?.takeIf { it.isNotEmpty() }
            if (errors != null) {
                val message = errors.joinToString("; ") { element ->
                    element.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: element.toString()
                }
                throw SourceHostException("GraphQL error: $message")
            }

            root["data"]?.jsonObject
                ?: throw SourceHostException("GraphQL response has no data: ${body.take(500)}")
        }

    suspend fun getBytes(pathOrUrl: String): Pair<ByteArray, String?> = withContext(Dispatchers.IO) {
        val url = if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            pathOrUrl
        } else {
            baseUrl + (if (pathOrUrl.startsWith("/")) pathOrUrl else "/$pathOrUrl")
        }

        val request = Request.Builder().url(url).get().build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw SourceHostException("Image download failed: HTTP ${response.code} for $url")
                }
                response.body.bytes() to response.body.contentType()?.toString()
            }
        } catch (e: IOException) {
            throw SourceHostException("Image download failed for $url: ${e.message}", e)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(240, TimeUnit.SECONDS)
            .build()
    }
}

/** Pulls a nested object by path, e.g. `data.path("sources", "nodes")`. */
internal fun JsonObject.path(vararg keys: String): JsonElement? {
    var current: JsonElement = this
    for (key in keys) {
        current = (current as? JsonObject)?.get(key) ?: return null
    }
    return current
}
