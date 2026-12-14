package app.shiori.sourcehost.native.extension

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/**
 * T29: host-side icon extraction and caching, without AndroidCompat or a real extension.
 *
 * Covers the three acceptance cases (PNG icon, vector-only skip, no icon) plus the cache contract:
 * one extraction per extension version, a cached "no icon" decision, and a refresh when the
 * package changes (upgrade).
 */
class ExtensionIconExtractorTest {

    private fun png(width: Int, height: Int, color: Int = Color.RED.rgb): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        graphics.color = Color(color)
        graphics.fillRect(0, 0, width, height)
        graphics.dispose()
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    private fun zip(path: Path, entries: Map<String, ByteArray>) {
        Files.createDirectories(path.parent)
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private val identity = ExtensionIdentity(
        packageName = "eu.kanade.tachiyomi.extension.zh.test",
        versionName = "1.0.0",
    )

    @Test
    fun embeddedInstallerIconWins() {
        val dir = Files.createTempDirectory("t29-embedded")
        try {
            val jar = dir.resolve("test.jar")
            val icon = png(16, 16)
            zip(
                jar,
                mapOf(
                    ExtensionIconExtractor.EMBEDDED_ENTRY to icon,
                    "res/big.png" to png(64, 64),
                    "eu/kanade/Source.class" to byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()),
                ),
            )
            val result = ExtensionIconExtractor.fromPackage(jar, isApk = false)
            assertTrue(result.found)
            assertTrue(result.origin.startsWith("embedded:"))
            assertArrayEquals(icon, result.bytes)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun resFallbackPicksTheLargestPng() {
        val dir = Files.createTempDirectory("t29-res")
        try {
            val jar = dir.resolve("test.jar")
            val small = png(24, 24)
            val large = png(96, 96)
            zip(jar, mapOf("res/a.png" to small, "res/b.png" to large))
            val result = ExtensionIconExtractor.fromPackage(jar, isApk = false)
            assertTrue(result.found)
            assertTrue(result.origin.startsWith("res-fallback:"))
            assertArrayEquals(large, result.bytes)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun vectorDrawableOnlyIsSkippedWithAReason() {
        val dir = Files.createTempDirectory("t29-vector")
        try {
            val jar = dir.resolve("vector.jar")
            zip(jar, mapOf("res/ic_launcher.xml" to "<vector/>".toByteArray()))
            val result = ExtensionIconExtractor.fromPackage(jar, isApk = false)
            assertFalse(result.found)
            assertTrue(result.origin.startsWith("vector-only:"), result.origin)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun extensionWithoutIconReportsNoIcon() {
        val dir = Files.createTempDirectory("t29-none")
        try {
            val jar = dir.resolve("none.jar")
            zip(jar, mapOf("eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3)))
            val result = ExtensionIconExtractor.fromPackage(jar, isApk = false)
            assertFalse(result.found)
            assertEquals("no-icon", result.origin)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun invalidPngInEmbeddedEntryFallsBackInsteadOfReturningGarbage() {
        val dir = Files.createTempDirectory("t29-garbage")
        try {
            val jar = dir.resolve("garbage.jar")
            val real = png(32, 32)
            zip(
                jar,
                mapOf(
                    ExtensionIconExtractor.EMBEDDED_ENTRY to "not-a-png".toByteArray(),
                    "res/real.png" to real,
                ),
            )
            val result = ExtensionIconExtractor.fromPackage(jar, isApk = false)
            assertTrue(result.found)
            assertArrayEquals(real, result.bytes)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun cacheExtractsOnceAndReusesTheFile() {
        val dir = Files.createTempDirectory("t29-cache")
        try {
            val extensions = dir.resolve("extensions")
            val cache = ExtensionIconCache(dir.resolve("icon-cache"))
            val jar = extensions.resolve("test.jar")
            val icon = png(48, 48)
            zip(
                jar,
                mapOf(
                    ExtensionIconExtractor.EMBEDDED_ENTRY to icon,
                    "eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3),
                ),
            )

            val first = cache.resolve(jar, isApk = false, identity = identity)
            assertNotNull(first.iconUrl)
            assertFalse(first.cached)
            assertTrue(first.iconUrl!!.startsWith("file:"))
            val file = Path.of(java.net.URI(first.iconUrl))
            assertTrue(Files.isRegularFile(file))
            assertArrayEquals(icon, Files.readAllBytes(file))
            val mtime = Files.getLastModifiedTime(file)

            val second = cache.resolve(jar, isApk = false, identity = identity)
            assertTrue(second.cached, "second resolve must hit the cache")
            assertEquals(first.iconUrl, second.iconUrl)
            assertEquals(mtime, Files.getLastModifiedTime(file), "cache hit must not rewrite the file")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun noIconDecisionIsCachedToo() {
        val dir = Files.createTempDirectory("t29-cache-none")
        try {
            val cache = ExtensionIconCache(dir.resolve("icon-cache"))
            val jar = dir.resolve("none.jar")
            zip(jar, mapOf("eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3)))

            val first = cache.resolve(jar, isApk = false, identity = identity)
            assertEquals(null, first.iconUrl)
            assertFalse(first.cached)
            val second = cache.resolve(jar, isApk = false, identity = identity)
            assertEquals(null, second.iconUrl)
            assertTrue(second.cached)
            assertTrue(second.origin.startsWith("cached-none:"), second.origin)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun upgradingTheExtensionExtractsANewIcon() {
        val dir = Files.createTempDirectory("t29-upgrade")
        try {
            val cache = ExtensionIconCache(dir.resolve("icon-cache"))
            val jar = dir.resolve("test.jar")
            val oldIcon = png(24, 24, Color.RED.rgb)
            zip(
                jar,
                mapOf(
                    ExtensionIconExtractor.EMBEDDED_ENTRY to oldIcon,
                    "eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3),
                ),
            )
            val old = cache.resolve(jar, isApk = false, identity = identity.copy(versionName = "1.0.0"))
            assertNotNull(old.iconUrl)

            // "Upgrade": new version + new embedded icon, file rewritten (mtime/size change).
            Thread.sleep(20)
            val newIcon = png(64, 64, Color.GREEN.rgb)
            zip(
                jar,
                mapOf(
                    ExtensionIconExtractor.EMBEDDED_ENTRY to newIcon,
                    "eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3),
                ),
            )
            val upgraded = cache.resolve(jar, isApk = false, identity = identity.copy(versionName = "2.0.0"))
            assertNotNull(upgraded.iconUrl)
            assertFalse(upgraded.cached)
            assertFalse(old.iconUrl == upgraded.iconUrl, "upgraded version must use a fresh cache entry")
            assertArrayEquals(newIcon, Files.readAllBytes(Path.of(java.net.URI(upgraded.iconUrl!!))))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyJarUsesTheSiblingApkIcon() {
        val dir = Files.createTempDirectory("t29-sibling")
        try {
            val jar = dir.resolve("tachiyomi-zh.test-v1.0.0.jar")
            zip(jar, mapOf("eu/kanade/Source.class" to byteArrayOf(0, 1, 2, 3)))
            val apk = dir.resolve("tachiyomi-zh.test-v1.0.0.apk")
            val icon = png(72, 72)
            // The APK branch looks at res/ when there is no manifest/arsc; enough to prove the
            // sibling lookup path (a real APK exercises arsc in the acceptance run).
            zip(apk, mapOf("res/icon.png" to icon))

            val result = ExtensionIconCache(dir.resolve("icon-cache"))
                .resolve(jar, isApk = false, identity = identity)
            assertNotNull(result.iconUrl)
            assertTrue(result.origin.contains("sibling"), result.origin)
            assertArrayEquals(icon, Files.readAllBytes(Path.of(java.net.URI(result.iconUrl!!))))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
