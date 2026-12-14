package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import exh.log.EHLogLevel
import exh.log.redactSourceCredentials
import exh.pref.DelegateSourcePreferences
import logcat.LogPriority
import okhttp3.Cache
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.IOException
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.random.Random

/**
 * JVM port of upstream `core:common` NetworkHelper.
 *
 * Signature-compatible with the Android class (same FQCN, same open members), so extension
 * bytecode compiled against the Android artifact links against it unchanged in a host
 * process. Two deliberate differences, both outside the extension ABI:
 *
 *  - the desktop `CloudflareInterceptor` reports an interactive challenge; it does not use
 *    Android WebView or attempt to solve one,
 *  - the HTTP cache lives under `java.io.tmpdir` instead of `Context.cacheDir`, so the UI
 *    process never touches an Android class. The `context` parameter is kept only because
 *    upstream's constructor has it (host process can pass the androidcompat Application).
 *
 * `client` is `open` because HttpSource overrides it inside an anonymous subclass.
 */
open class NetworkHelper(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
    private val preferences: NetworkPreferences,
    val delegateSourcePreferences: DelegateSourcePreferences,
) {

    open val cookieJar = AndroidCookieJar()

    private val delegatedSourcesEnabled = delegateSourcePreferences.delegateSources().get()

    private fun clientBuilder(
        connectTimeout: Long = 30,
        readTimeout: Long = 30,
        callTimeout: Long = 120,
    ): OkHttpClient.Builder = run {
        val builder = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(connectTimeout, TimeUnit.SECONDS)
            .readTimeout(readTimeout, TimeUnit.SECONDS)
            .callTimeout(callTimeout, TimeUnit.SECONDS)
            .cache(
                Cache(
                    directory = networkCacheDir(),
                    maxSize = 5L * 1024 * 1024, // 5 MiB
                ),
            )
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor())

        if (EHLogLevel.isExtraLogging()) {
            val httpLoggingInterceptor = HttpLoggingInterceptor().apply {
                redactSourceCredentials()
                level = HttpLoggingInterceptor.Level.HEADERS
            }
            builder.addNetworkInterceptor(httpLoggingInterceptor)
        }

        when (preferences.dohProvider().get()) {
            PREF_DOH_CLOUDFLARE -> builder.dohCloudflare()
            PREF_DOH_GOOGLE -> builder.dohGoogle()
            PREF_DOH_ADGUARD -> builder.dohAdGuard()
            PREF_DOH_QUAD9 -> builder.dohQuad9()
            PREF_DOH_ALIDNS -> builder.dohAliDNS()
            PREF_DOH_DNSPOD -> builder.dohDNSPod()
            PREF_DOH_360 -> builder.doh360()
            PREF_DOH_QUAD101 -> builder.dohQuad101()
            PREF_DOH_MULLVAD -> builder.dohMullvad()
            PREF_DOH_CONTROLD -> builder.dohControlD()
            PREF_DOH_NJALLA -> builder.dohNajalla()
            PREF_DOH_SHECAN -> builder.dohShecan()
            else -> builder
        }
    }

    open val client by lazy {
        clientBuilder()
            // KMK: MangaDex cover hot-link protection.
            .addInterceptor { chain ->
                val originalRequest = chain.request()
                val url = originalRequest.url

                if (!delegatedSourcesEnabled ||
                    url.host != "uploads.mangadex.org" ||
                    !url.encodedPath.startsWith("/covers/")
                ) {
                    return@addInterceptor chain.proceed(originalRequest)
                }

                val newRequest = originalRequest
                    .newBuilder()
                    .header("Referer", "https://mangadex.org/")
                    .header("Origin", "https://mangadex.org")
                    .header("sec-fetch-dest", "image")
                    .header("sec-fetch-mode", "no-cors")
                    .build()

                chain.proceed(newRequest)
            }
            .build()
    }

    private fun clientWithTimeOut(
        connectTimeout: Long = 30,
        readTimeout: Long = 30,
        callTimeout: Long = 120,
    ) = clientBuilder(connectTimeout, readTimeout, callTimeout).build()

    /**
     * Allow to download a big file with retry & resume capability because
     * normally it would get a Timeout exception.
     */
    fun downloadFileWithResume(url: String, outputFile: File, progressListener: ProgressListener) {
        val client = clientWithTimeOut(callTimeout = 120)

        var downloadedBytes: Long
        var attempt = 0

        while (attempt < MAX_RETRY) {
            try {
                downloadedBytes = outputFile.length()
                val request = GET(
                    url = url,
                    headers = Headers.Builder()
                        .add("Range", "bytes=$downloadedBytes-")
                        .build(),
                )

                var failed = false
                client.newCachelessCallWithProgress(request, progressListener).execute().use { response ->
                    if (response.isSuccessful || response.code == 206) {
                        saveResponseToFile(response, outputFile, downloadedBytes)
                        if (response.isSuccessful) {
                            return
                        }
                    } else {
                        attempt++
                        logcat(LogPriority.ERROR) { "Unexpected response code: ${response.code}. Retrying..." }
                        if (response.code == 416) {
                            outputFile.delete()
                        }
                        failed = true
                    }
                }
                if (failed) exponentialBackoff(attempt - 1)
            } catch (e: IOException) {
                logcat(LogPriority.ERROR) { "Download interrupted: ${e.message}. Retrying..." }
                attempt++
                exponentialBackoff(attempt - 1)
            }
        }
        throw IOException("Max retry attempts reached.")
    }

    private fun saveResponseToFile(response: Response, outputFile: File, startPosition: Long) {
        val body = response.body

        RandomAccessFile(outputFile, "rw").use { file ->
            file.seek(startPosition)
            body.byteStream().use { input ->
                val buffer = ByteArray(8 * 1024)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    file.write(buffer, 0, bytesRead)
                }
            }
        }
    }

    private fun exponentialBackoff(attempt: Int) {
        val backoffDelay = calculateExponentialBackoff(attempt)
        Thread.sleep(backoffDelay)
    }

    private fun calculateExponentialBackoff(
        attempt: Int,
        baseDelay: Long = 1000L,
        maxDelay: Long = 32000L,
    ): Long {
        val delay = baseDelay * 2.0.pow(attempt).toLong()
        logcat(LogPriority.ERROR) { "Exponential backoff delay: $delay ms" }
        return (delay + Random.nextLong(0, 1000)).coerceAtMost(maxDelay)
    }

    @Deprecated("The regular client handles Cloudflare by default", ReplaceWith("client"))
    @Suppress("UNUSED")
    open val cloudflareClient: OkHttpClient
        get() = client

    fun defaultUserAgentProvider() = preferences.defaultUserAgent().get().trim()

    private fun networkCacheDir(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "shiori-network-cache")
        dir.mkdirs()
        return dir
    }

    companion object {
        private const val MAX_RETRY = 5
    }
}
