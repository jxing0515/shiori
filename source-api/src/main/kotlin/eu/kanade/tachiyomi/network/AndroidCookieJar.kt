package eu.kanade.tachiyomi.network

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * JVM replacement for upstream `AndroidCookieJar` (which is a thin wrapper over
 * `android.webkit.CookieManager`).
 *
 * Same FQCN and same public surface (`saveFromResponse`, `loadForRequest`, `get`, `remove`,
 * `removeAll`), but backed by an in-memory store. `HttpSource.cookieJar` is typed
 * `AndroidCookieJar`, so the name is part of the extension ABI; the storage backend is not.
 *
 * Cookies do not survive a process restart. That is acceptable for the current milestone:
 * the extension host process is short-lived and owns the authoritative cookie jar inside
 * Suwayomi. Persistence is tracked in ABI_MANIFEST.md.
 */
class AndroidCookieJar : CookieJar {

    private val cookiesByHost = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val host = url.host
        val stored = cookiesByHost.getOrPut(host) { mutableListOf() }
        synchronized(stored) {
            for (cookie in cookies) {
                stored.removeAll { it.name == cookie.name && it.path == cookie.path }
                stored += cookie
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    fun get(url: HttpUrl): List<Cookie> {
        val stored = cookiesByHost[url.host] ?: return emptyList()
        synchronized(stored) {
            return stored.filter { it.matches(url) }
        }
    }

    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val stored = cookiesByHost[url.host] ?: return 0
        synchronized(stored) {
            val targets = if (cookieNames != null) {
                stored.filter { it.name in cookieNames }
            } else {
                stored.toList()
            }
            stored.removeAll(targets)
            return targets.size
        }
    }

    fun removeAll() {
        cookiesByHost.clear()
    }
}
