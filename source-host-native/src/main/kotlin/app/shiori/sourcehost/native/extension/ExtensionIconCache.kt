package app.shiori.sourcehost.native.extension

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Disk cache for extension icons (T29).
 *
 * The host extracts the icon **once** per extension version and stores the PNG under the host data
 * directory; `SourceDto.iconUrl` then carries a `file:` URI the UI can load through Coil without
 * ever touching extension bytecode. A cache hit never opens the APK/jar again, so restarting the
 * app does not re-parse resources.
 *
 * Cache key = package identity + jar/apk size & mtime (+ sibling apk state). Re-installing or
 * upgrading an extension changes those inputs, so the next load extracts the new icon instead of
 * serving a stale one. A "no icon" outcome is cached too (`.none` marker) — an extension whose
 * icon is an untranslatable vector is not re-parsed on every launch.
 *
 * Every failure is contained: a corrupt package or an unwritable cache directory returns
 * `iconUrl = null` with a reason; extension loading continues.
 */
class ExtensionIconCache(private val cacheDir: Path) {

    data class Resolution(
        /** `file:` URI for the UI, or null when there is no usable icon. */
        val iconUrl: String?,
        /** Origin or skip reason, for diagnostics/evidence. */
        val origin: String,
        val cached: Boolean,
    )

    fun resolve(packageFile: Path, isApk: Boolean, identity: ExtensionIdentity?): Resolution {
        val key = cacheKey(packageFile, identity)
        val png = cacheDir.resolve("$key.png")
        val marker = cacheDir.resolve("$key.none")
        return try {
            Files.createDirectories(cacheDir)
            if (Files.isRegularFile(png) && Files.size(png) > 0) {
                return Resolution(png.toUri().toString(), "cache:$key", cached = true)
            }
            if (Files.isRegularFile(marker)) {
                val reason = runCatching { Files.readString(marker).trim() }.getOrDefault("unknown")
                return Resolution(null, "cached-none:$reason", cached = true)
            }

            val extraction = extract(packageFile, isApk, identity)
            if (extraction.bytes != null) {
                val tmp = cacheDir.resolve(".$key.tmp")
                Files.write(tmp, extraction.bytes)
                moveAtomically(tmp, png)
                Files.deleteIfExists(marker)
                Resolution(png.toUri().toString(), extraction.origin, cached = false)
            } else {
                Files.writeString(marker, extraction.origin)
                Resolution(null, extraction.origin, cached = false)
            }
        } catch (e: Throwable) {
            Resolution(null, "icon-cache-error:${e::class.java.simpleName}: ${e.message}", cached = false)
        }
    }

    /** Test/diagnostic hook: the cache file name is stable for the same extension version. */
    fun cacheKey(packageFile: Path, identity: ExtensionIdentity?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(text: String) {
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        feed(packageFile.toAbsolutePath().normalize().toString())
        feed(fileState(packageFile))
        feed(identity?.packageName ?: "")
        feed(identity?.versionName ?: "")
        feed(identity?.versionCode?.toString() ?: "")
        siblingApk(packageFile)?.let {
            feed(it.toAbsolutePath().normalize().toString())
            feed(fileState(it))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun extract(
        packageFile: Path,
        isApk: Boolean,
        identity: ExtensionIdentity?,
    ): ExtensionIconExtractor.Extraction {
        val primary = ExtensionIconExtractor.fromPackage(packageFile, isApk)
        if (primary.found || isApk) return primary
        // Legacy jar produced before T29 (dex2jar drops res/): use the sibling APK when it is there.
        val sibling = siblingApk(packageFile) ?: return primary
        val fromApk = ExtensionIconExtractor.fromPackage(sibling, isApk = true)
        return if (fromApk.found) {
            ExtensionIconExtractor.Extraction(fromApk.bytes, "${fromApk.origin} (sibling ${sibling.fileName})")
        } else {
            ExtensionIconExtractor.Extraction(
                null,
                "${primary.origin}; sibling ${sibling.fileName}: ${fromApk.origin}",
            )
        }
    }

    private fun siblingApk(jar: Path): Path? {
        val name = jar.fileName.toString()
        if (!name.endsWith(".jar", ignoreCase = true)) return null
        val sibling = jar.resolveSibling(name.removeSuffix(".jar") + ".apk")
        return sibling.takeIf { Files.isRegularFile(it) }
    }

    private fun fileState(path: Path): String = try {
        "${Files.size(path)}:${Files.getLastModifiedTime(path).toMillis()}"
    } catch (_: Throwable) {
        "missing"
    }

    private fun moveAtomically(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }

}

