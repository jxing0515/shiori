package app.shiori.sourcehost.native.extension

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T22: the APK manifest reader (binary XML) — the APK branch of the installer depends on it. */
class AndroidManifestParserTest {

    @Test
    fun readsPackageVersionAndEntryClass() {
        val bytes = AxmlFixture.manifest()
        val result = AndroidManifestParser.parse(bytes)

        assertEquals("eu.kanade.tachiyomi.extension.zh.picacomic", result.packageName)
        assertEquals("1.4.8", result.versionName)
        assertEquals(8L, result.versionCode)
        // ".Picacomic" is resolved against the package, as the platform does.
        assertEquals("eu.kanade.tachiyomi.extension.zh.picacomic.Picacomic", result.entryClass)
        assertEquals("zh", result.lang)
    }

    @Test
    fun keepsFullyQualifiedEntryClassAndReadsLabelAndNsfwFlag() {
        val bytes = AxmlFixture.manifest(
            packageName = "eu.kanade.tachiyomi.extension.all.nhentaixxx",
            versionName = "1.4.8",
            versionCode = 8,
            entryClass = "eu.kanade.tachiyomi.extension.all.nhentaixxx.NHentaiXXXFactory",
            label = "Tachiyomi: NHentai.xxx",
            nsfw = true,
        )
        val result = AndroidManifestParser.parse(bytes)

        assertEquals(
            "eu.kanade.tachiyomi.extension.all.nhentaixxx.NHentaiXXXFactory",
            result.entryClass,
        )
        assertEquals("Tachiyomi: NHentai.xxx", result.displayName)
        assertTrue(result.nsfw)
        assertEquals("all", result.lang)
    }

    @Test
    fun missingEntryClassStaysNull() {
        val result = AndroidManifestParser.parse(AxmlFixture.manifest(entryClass = null))
        assertNull(result.entryClass)
        assertNull(result.displayName)
        assertFalse(result.nsfw)
    }

    @Test
    fun corruptDocumentIsRejectedWithAxmlException() {
        assertThrows(AndroidManifestParser.AxmlException::class.java) {
            AndroidManifestParser.parse(byteArrayOf(1, 2, 3, 4))
        }
        // Valid header, truncated body: must not read out of bounds.
        val truncated = AxmlFixture.manifest().copyOf(20)
        assertThrows(AndroidManifestParser.AxmlException::class.java) {
            AndroidManifestParser.parse(truncated)
        }
    }

    @Test
    fun extensionLangOnlyAcceptsTheTachiyomiLayout() {
        assertEquals("zh", AndroidManifestParser.extensionLang("eu.kanade.tachiyomi.extension.zh.picacomic"))
        assertEquals("all", AndroidManifestParser.extensionLang("eu.kanade.tachiyomi.extension.all.nhentaixxx"))
        assertNull(AndroidManifestParser.extensionLang("com.example.extension"))
        assertNull(AndroidManifestParser.extensionLang("eu.kanade.tachiyomi.extension"))
        assertNull(AndroidManifestParser.extensionLang(null))
    }
}

