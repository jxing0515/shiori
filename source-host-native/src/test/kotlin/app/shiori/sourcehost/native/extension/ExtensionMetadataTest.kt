package app.shiori.sourcehost.native.extension

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** T22: identity, naming, version ordering and jar rewriting (the installer's building blocks). */
class ExtensionMetadataTest {

    @Test
    fun versionOrderingHandlesSegmentsPrefixesAndTrailingZeros() {
        assertTrue(ExtensionVersions.compare("1.4.10", "1.4.8") > 0)
        assertTrue(ExtensionVersions.compare("1.5", "1.4.99") > 0)
        assertEquals(0, ExtensionVersions.compare("1.4.8", "v1.4.8"))
        assertEquals(0, ExtensionVersions.compare("1.4", "1.4.0"))
        assertTrue(ExtensionVersions.compare("1.4.8", "1.4.8.1") < 0)
        assertTrue(ExtensionVersions.compare("2.0-beta", "1.9") > 0)
    }

    @Test
    fun installDecisionUsesVersionCodeWhenBothSidesHaveOne() {
        // Version names disagree, but the code is authoritative (Android semantics).
        assertTrue(ExtensionVersions.isSame("9.9.9", 9, "1.0.0", 9))
        assertTrue(ExtensionVersions.isNewer("1.0.0", 10, "9.9.9", 9))
        assertFalse(ExtensionVersions.isNewer("9.9.9", 8, "1.0.0", 9))
        // Missing code on either side falls back to the version name.
        assertTrue(ExtensionVersions.isNewer("1.4.9", 0, "1.4.8", 0))
        assertFalse(ExtensionVersions.isNewer("1.4.7", 8, "1.4.8", 0))
    }

    @Test
    fun fileNameFollowsTheExistingExtensionDirectoryConvention() {
        val identity = ExtensionIdentity(
            packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
            versionName = "1.4.8",
            lang = "zh",
        )
        assertEquals("tachiyomi-zh.picacomic-v1.4.8.jar", identity.fileName())
        assertEquals("zh.picacomic", identity.tachiyomiId)
        assertEquals("picacomic", identity.shortName)

        val unprefixed = ExtensionIdentity(
            packageName = "com.example.extension",
            versionName = "2.0",
        )
        assertEquals("tachiyomi-com.example.extension-v2.0.jar", unprefixed.fileName())
    }

    @Test
    fun fileNameIdentityKeepsPreInstalledJarsWorking() {
        val copyManga = ExtensionIdentity.fromFileName(Path.of("tachiyomi-zh.copymanga-v1.4.79.jar"))!!
        assertEquals("eu.kanade.tachiyomi.extension.zh.copymanga", copyManga.packageName)
        assertEquals("v1.4.79", copyManga.versionName)
        assertEquals("zh", copyManga.lang)

        // Pre-T22 Suwayomi jars (`base(5)-v1.6.87.jar`) do not follow the layout; they must not
        // be guessed into an Android package name, so they can never collide with a real one.
        val legacy = ExtensionIdentity.fromFileName(Path.of("base(5)-v1.6.87.jar"))!!
        assertEquals("base(5)", legacy.packageName)
        assertEquals("v1.6.87", legacy.versionName)
        assertNull(legacy.lang)
    }

    @Test
    fun jarManifestAttributesRoundTripAndWinOverTheFileName() {
        val identity = ExtensionIdentity(
            packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
            versionName = "1.4.8",
            versionCode = 8,
            lang = "zh",
            displayName = "Tachiyomi: Picacomic",
            entryClass = "eu.kanade.tachiyomi.extension.zh.picacomic.Picacomic",
        )
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            identity.toManifestAttributes().forEach { (key, value) ->
                mainAttributes[Attributes.Name(key)] = value
            }
        }
        val attributes = manifest.mainAttributes.entries.associate { it.key.toString() to it.value.toString() }
        val parsed = ExtensionIdentity.fromJarManifest(attributes, Path.of("renamed.jar"))!!
        assertEquals(identity, parsed)
        assertEquals(identity.fileName(), parsed.fileName())
    }

    @Test
    fun rewriteJarKeepsClassesWritesMetadataAndDropsSignatures() {
        val dir = Files.createTempDirectory("shiori-jar-test")
        try {
            val source = dir.resolve("input.jar")
            JarOutputStream(Files.newOutputStream(source)).use { jar ->
                jar.putNextEntry(JarEntry("eu/example/Source.class"))
                jar.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
                jar.closeEntry()
                jar.putNextEntry(JarEntry("META-INF/CERT.SF"))
                jar.write("signature".toByteArray())
                jar.closeEntry()
            }
            val target = dir.resolve("output.jar")
            ExtensionJars.rewriteWithManifest(
                source,
                target,
                mapOf(
                    ExtensionManifestKeys.PACKAGE to "eu.kanade.tachiyomi.extension.zh.example",
                    ExtensionManifestKeys.VERSION to "1.0.0",
                    ExtensionManifestKeys.CLASS to "eu.kanade.tachiyomi.extension.zh.example.Example",
                ),
            )

            assertTrue(ExtensionJars.hasClasses(target))
            val attributes = ExtensionJars.readManifestAttributes(target)
            assertEquals(
                "eu.kanade.tachiyomi.extension.zh.example",
                attributes[ExtensionManifestKeys.PACKAGE],
            )
            assertEquals("1.0.0", attributes[ExtensionManifestKeys.VERSION])

            val entries = java.util.jar.JarFile(target.toFile()).use { jar ->
                jar.entries().asSequence().map { it.name }.toList()
            }
            assertTrue(entries.contains("eu/example/Source.class"))
            assertFalse(entries.any { it.contains("CERT.SF") })
            assertNotNull(entries.find { it.equals("META-INF/MANIFEST.MF", ignoreCase = true) })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

