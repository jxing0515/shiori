package app.shiori.sourcehost.api

/**
 * Normalises a manga cover URL coming from an extension (T19).
 *
 * `SManga.thumbnail_url` is documented upstream as an absolute URL, but in practice a number of
 * extensions fill it with a site-relative path (`/uploads/cover.jpg`, `uploads/cover.jpg`) or a
 * protocol-relative URL (`//cdn.example/x.jpg`). Passing those straight to the UI would make Coil
 * fail with an unhelpful error for every cover of the source, so the host resolves them against
 * the source's own base URL before they cross the process boundary.
 *
 * Rules:
 *  - blank / null                -> null (UI keeps its placeholder);
 *  - already absolute (`a://`)   -> unchanged (also `data:`, `file:`);
 *  - `//host/path`               -> scheme of [sourceBaseUrl];
 *  - `/path` or `path`           -> `sourceBaseUrl` + path;
 *  - relative without a base     -> null (cannot be resolved: better a placeholder than a fake
 *    URL that 404s on every list scroll).
 *
 * Pure Kotlin, no Android/OkHttp types, so it is unit-testable on the JVM and safe to use in the
 * host process.
 */
object CoverUrlResolver {

    fun resolve(thumbnailUrl: String?, sourceBaseUrl: String?): String? {
        val raw = thumbnailUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null

        if (raw.startsWith("//")) {
            val scheme = schemeOf(sourceBaseUrl) ?: return null
            return "$scheme:$raw"
        }
        if (hasScheme(raw)) return raw
        // Opaque schemes have no `//` authority: `data:` covers are self-contained; `file:` paths
        // are already absolute. Treat them as final instead of prefixing a website base URL.
        if (raw.startsWith("data:") || raw.startsWith("file:")) return raw

        val base = sourceBaseUrl?.trim()?.takeIf { hasScheme(it) } ?: return null
        return base.trimEnd('/') + "/" + raw.trimStart('/')
    }

    private fun hasScheme(value: String): Boolean {
        val index = value.indexOf("://")
        if (index <= 0) return false
        // A Windows path like `C:/x` contains "://"? No: it has ":/" only. Accept letters/digits/
        // +.- as a scheme, which covers http, https, file, data (data: has no //, see below).
        return value.substring(0, index).all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
    }

    private fun schemeOf(baseUrl: String?): String? {
        val value = baseUrl?.trim().orEmpty()
        val index = value.indexOf("://")
        if (index <= 0) return null
        return value.substring(0, index)
    }
}
