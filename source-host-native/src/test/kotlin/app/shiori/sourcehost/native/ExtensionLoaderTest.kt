package app.shiori.sourcehost.native

import app.shiori.sourcehost.native.extension.AxmlFixture
import app.shiori.sourcehost.native.extension.ExtensionManifestKeys
import app.shiori.sourcehost.native.fixture.FixtureFactory
import app.shiori.sourcehost.native.fixture.IdOnlySource
import app.shiori.sourcehost.native.fixture.PlainFixture
import org.junit.jupiter.api.Assertions.assertEquals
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * T51/H2/H3/H5: the loader's discovery priority and failure classification.
 *
 * Each test builds a real jar from compiled fixture classes (`app.shiori.sourcehost.native.fixture`)
 * and points a fresh [ExtensionLoader] at its own temp directory, so the assertions describe the
 * production code path `loadAll()` → `loadSources()` without mocks.
 *
 * The matrix for the machine's real 8-jar directory lives in `docs/tasks/T51-ext-loader.md`; these
 * tests pin the rules that matrix depends on:
 *  - factory/entry class first → a source class without a no-arg constructor is *not* a failure;
 *  - a jar whose only source class has no no-arg constructor still fails loudly (no silent skip);
 *  - entry class priority: jar manifest → sibling APK manifest → factory scan → concrete scan;
 *  - a sibling APK may only contribute an entry class that the jar actually contains;
 *  - a jar without any CatalogueSource/SourceFactory is skipped by content, not by file name.
 */
class ExtensionLoaderTest {

    @Test
    fun factoryFirstAvoidsNoArgConstructorNoise() {
        val dir = tempDir("t51-factory")
        writeJar(dir.resolve("fixture.jar"), listOf(FixtureFactory::class.java, IdOnlySource::class.java))

        withLoader(dir) { loader ->
            val result = loader.loadAll()

            assertEquals(emptyList<String>(), result.failures)
            assertTrue(result.failures.none { it.contains("NoSuchMethodException") })
            assertEquals(listOf("Fixture one", "Fixture two"), result.sources.map { it.dto.name })
            assertEquals(emptyList<String>(), result.duplicates)

            val jar = result.jars.single()
            assertEquals("factory:${FixtureFactory::class.java.name}", jar.loadedVia)
            assertNull(jar.entryClassSource)
            assertNull(jar.error)
            // The skipped concrete class is explained, not silently dropped.
            assertTrue(jar.warnings.any { it.contains("未再实例化 1 个具体类") }, jar.warnings.toString())
        }
    }

    @Test
    fun jarWithOnlyANoArgLessSourceStillFailsLoudly() {
        val dir = tempDir("t51-broken")
        writeJar(dir.resolve("broken.jar"), listOf(IdOnlySource::class.java))

        withLoader(dir) { loader ->
            val result = loader.loadAll()

            assertEquals(0, result.sources.size)
            assertEquals(1, result.failures.size)
            assertTrue(result.failures.single().contains("NoSuchMethodException"), result.failures.toString())
            assertNotNull(result.jars.single().error)
            assertNull(result.jars.single().loadedVia)
        }
    }

    @Test
    fun jarManifestEntryClassWinsOverTheClassScan() {
        val dir = tempDir("t51-manifest")
        val jar = dir.resolve("tachiyomi-en.fixture-v1.0.jar")
        writeJar(
            jar,
            listOf(FixtureFactory::class.java, IdOnlySource::class.java),
            mapOf(
                ExtensionManifestKeys.PACKAGE to "eu.kanade.tachiyomi.extension.en.fixture",
                ExtensionManifestKeys.VERSION to "1.0",
                ExtensionManifestKeys.CLASS to FixtureFactory::class.java.name,
            ),
        )

        withLoader(dir) { loader ->
            assertEquals(FixtureFactory::class.java.name, loader.identityOf(jar)?.entryClass)

            val result = loader.loadAll()
            assertEquals(emptyList<String>(), result.failures)
            assertEquals(2, result.sources.size)
            val state = result.jars.single()
            assertEquals("entry-class:${FixtureFactory::class.java.name}", state.loadedVia)
            assertEquals("jar-manifest", state.entryClassSource)
        }
    }

    @Test
    fun siblingApkManifestRecoversTheEntryClassOfAPreT22Jar() {
        val dir = tempDir("t51-apk")
        val jar = dir.resolve("base.jar")
        writeJar(jar, listOf(FixtureFactory::class.java, IdOnlySource::class.java))
        writeApk(dir.resolve("base.apk"), FixtureFactory::class.java.name)

        withLoader(dir) { loader ->
            val identity = loader.identityOf(jar)
            assertEquals(FixtureFactory::class.java.name, identity?.entryClass)
            // The APK is also the only source of package/version for a jar without metadata.
            assertEquals("eu.kanade.tachiyomi.extension.en.fixture", identity?.packageName)
            assertEquals("1.0.0", identity?.versionName)

            val result = loader.loadAll()
            assertEquals(emptyList<String>(), result.failures)
            assertEquals(2, result.sources.size)
            val state = result.jars.single()
            assertEquals("entry-class:${FixtureFactory::class.java.name}", state.loadedVia)
            assertEquals("apk-manifest", state.entryClassSource)
            assertEquals(
                "eu.kanade.tachiyomi.extension.en.fixture",
                result.sources.first().dto.extensionPackage,
            )
        }
    }

    @Test
    fun siblingApkEntryClassAbsentFromTheJarIsIgnored() {
        val dir = tempDir("t51-apk-stray")
        val jar = dir.resolve("base.jar")
        writeJar(jar, listOf(IdOnlySource::class.java))
        // The APK names a factory this jar does not carry: it must not redirect the loader.
        writeApk(dir.resolve("base.apk"), FixtureFactory::class.java.name)

        withLoader(dir) { loader ->
            assertNull(loader.identityOf(jar)?.entryClass)
            val result = loader.loadAll()
            // Falls back to the concrete scan, which fails for real (no no-arg constructor).
            assertEquals(1, result.failures.size)
            assertTrue(result.failures.single().contains("NoSuchMethodException"))
        }
    }

    @Test
    fun entryClassFailureIsDowngradedWhenAFactoryStillYieldsSources() {
        val dir = tempDir("t51-downgrade")
        val jar = dir.resolve("base.jar")
        writeJar(
            jar,
            listOf(FixtureFactory::class.java, IdOnlySource::class.java),
            mapOf(
                ExtensionManifestKeys.PACKAGE to "eu.kanade.tachiyomi.extension.en.fixture",
                ExtensionManifestKeys.VERSION to "1.0",
                ExtensionManifestKeys.CLASS to IdOnlySource::class.java.name,
            ),
        )
        // A sibling APK exists too; the jar manifest stays authoritative.
        writeApk(dir.resolve("base.apk"), FixtureFactory::class.java.name)

        withLoader(dir) { loader ->
            assertEquals(IdOnlySource::class.java.name, loader.identityOf(jar)?.entryClass)

            val result = loader.loadAll()
            assertEquals(emptyList<String>(), result.failures)
            assertEquals(2, result.sources.size)
            assertEquals("factory:${FixtureFactory::class.java.name}", result.jars.single().loadedVia)
            // The declared entry class failed, but the factory covered the jar: debug, not failure.
            assertTrue(
                result.warnings.any {
                    it.contains("entry-class:${IdOnlySource::class.java.name}") &&
                        it.contains("NoSuchMethodException")
                },
                result.warnings.toString(),
            )
        }
    }

    @Test
    fun jarWithoutAnyCatalogueSourceIsSkippedInsteadOfFailing() {
        val dir = tempDir("t51-skip")
        // e.g. Suwayomi's fake "Local source" base.jar: classes load, but nothing is a source.
        writeJar(dir.resolve("base.jar"), listOf(PlainFixture::class.java))

        withLoader(dir) { loader ->
            val result = loader.loadAll()

            assertEquals(emptyList<String>(), result.failures)
            assertEquals(0, result.sources.size)
            val state = result.jars.single()
            assertEquals("skipped:no-catalogue-source", state.loadedVia)
            assertNull(state.error)
            assertTrue(result.warnings.any { it.contains("没有 CatalogueSource") }, result.warnings.toString())
        }
    }

    @Test
    fun declaredEntryClassThatDoesNotExistIsARealFailure() {
        val dir = tempDir("t51-entry-missing")
        val jar = dir.resolve("tachiyomi-en.fixture-v1.0.jar")
        val missing = "eu.kanade.tachiyomi.extension.en.fixture.MissingFactory"
        // Installer metadata claims an entry class; the jar carries only a non-source class.
        writeJar(
            jar,
            listOf(PlainFixture::class.java),
            mapOf(
                ExtensionManifestKeys.PACKAGE to "eu.kanade.tachiyomi.extension.en.fixture",
                ExtensionManifestKeys.VERSION to "1.0",
                ExtensionManifestKeys.CLASS to missing,
            ),
        )

        withLoader(dir) { loader ->
            assertEquals(missing, loader.identityOf(jar)?.entryClass)
            val result = loader.loadAll()
            assertEquals(1, result.failures.size)
            assertTrue(result.failures.single().contains("MissingFactory"), result.failures.toString())
            assertEquals(0, result.sources.size)
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun tempDir(prefix: String): Path = Files.createTempDirectory(prefix)

    /**
     * Writes a jar containing the compiled classes of [classes] (their bytes are read back from the
     * test classpath), optionally with the installer-written `Tachiyomi-Extension-*` manifest.
     */
    private fun writeJar(
        target: Path,
        classes: List<Class<*>>,
        manifestAttributes: Map<String, String> = emptyMap(),
    ) {
        val manifest = if (manifestAttributes.isEmpty()) {
            null
        } else {
            Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                manifestAttributes.forEach { (key, value) ->
                    mainAttributes[Attributes.Name(key)] = value
                }
            }
        }
        // JarOutputStream(out, null) throws NPE by contract; a jar without metadata needs the
        // one-argument constructor (a real pre-T22 jar also has no MANIFEST.MF).
        val output = Files.newOutputStream(target)
        val jar = if (manifest == null) JarOutputStream(output) else JarOutputStream(output, manifest)
        jar.use { stream ->
            val seen = HashSet<String>()
            for (clazz in classes) {
                val entryName = clazz.name.replace('.', '/') + ".class"
                if (!seen.add(entryName)) continue
                stream.putNextEntry(JarEntry(entryName))
                stream.write(classBytes(clazz))
                stream.closeEntry()
            }
        }
    }

    private fun classBytes(clazz: Class<*>): ByteArray {
        val resource = clazz.name.replace('.', '/') + ".class"
        val stream = requireNotNull(clazz.getResourceAsStream("/$resource")) {
            "class bytes not found on the test classpath: $resource"
        }
        return stream.use { it.readBytes() }
    }

    /** A minimal extension APK: a zip with the binary `AndroidManifest.xml` only. */
    private fun writeApk(
        target: Path,
        entryClass: String,
        packageName: String = "eu.kanade.tachiyomi.extension.en.fixture",
    ) {
        val manifest = AxmlFixture.manifest(
            packageName = packageName,
            versionName = "1.0.0",
            versionCode = 10,
            entryClass = entryClass,
        )
        ZipOutputStream(Files.newOutputStream(target)).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(manifest)
            zip.closeEntry()
        }
    }
}

/**
 * Opens a loader for one test and always releases its jar class loaders (Windows locks the files).
 */
private inline fun <R> withLoader(dir: Path, block: (ExtensionLoader) -> R): R {
    val loader = ExtensionLoader(dir)
    return try {
        block(loader)
    } finally {
        loader.close()
    }
}

