package exh.log

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

/**
 * JVM replacement for upstream `exh.log.EHNetworkLogging` (XLog -> [Logger]).
 * Behaviour preserved: only injects a BODY logger when the user opted into EXTREME logging,
 * and pretty-prints payloads as JSON when they parse.
 */
fun OkHttpClient.Builder.maybeInjectEHLogger(): OkHttpClient.Builder {
    if (EHLogLevel.isExtremeLogging()) {
        val logger = Loggers.tag("||EH-NETWORK-JSON")
        val httpLogger = HttpLoggingInterceptor.Logger { message ->
            runCatching { Json.decodeFromString<Any>(message); logger.json(message) }
                .onFailure { logger.d(message) }
        }
        return addInterceptor(HttpLoggingInterceptor(httpLogger).apply {
            redactSourceCredentials()
            level = HttpLoggingInterceptor.Level.BODY
        })
    }
    return this
}

fun HttpLoggingInterceptor.redactSourceCredentials() {
    for (name in listOf("Authorization", "Proxy-Authorization", "X-API-Key", "Cookie", "Set-Cookie")) {
        redactHeader(name)
    }
}
