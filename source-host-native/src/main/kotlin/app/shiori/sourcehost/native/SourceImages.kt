package app.shiori.sourcehost.native

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** The image proxy accepts a URL from the renderer. Use source credentials only for its own
 * server, not arbitrary image hosts. Never put the headers into IPC, image URLs or the cache. */
internal fun fetchSourceImage(source: HttpSource?, imageUrl: String, publicClient: OkHttpClient): Response {
    val plain = Request.Builder().url(imageUrl).build()
    val origin = source?.baseUrl?.toHttpUrlOrNull()
    if (origin == null || !origin.sameOrigin(plain.url)) return publicClient.newCall(plain).execute()

    val request = source.imageRequestForHost(Page(0, imageUrl, imageUrl))
    if (!origin.sameOrigin(request.url)) throw IOException("扩展图片请求更换了服务器，不转发凭据")
    // Interceptors/Authenticator are part of the extension's transport (Komga supports both
    // X-API-Key and a 401 Basic challenge). Re-check on the wire for every redirect as well:
    // OkHttp strips Authorization across origins, but not an extension's custom API key.
    val client = source.client.newBuilder().cache(null).addNetworkInterceptor { chain ->
        if (!origin.sameOrigin(chain.request().url)) throw IOException("图片重定向更换了服务器，不转发凭据")
        chain.proceed(chain.request())
    }.build()
    return client.newCall(request).execute()
}

private fun HttpUrl.sameOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port
