package app.shiori.sourcehost.ipc

import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionUninstallCode
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.InstalledExtensionDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T22 wire mapping: the install/uninstall/inventory DTOs must survive the IPC boundary unchanged,
 * including the failure codes the UI turns into user-facing reasons.
 */
class WireCodecExtensionTest {

    @Test
    fun installedExtensionRoundTripsEveryField() {
        val dto = InstalledExtensionDto(
            packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
            versionName = "1.4.8",
            versionCode = 8,
            fileName = "tachiyomi-zh.picacomic-v1.4.8.jar",
            path = "C:/data/extensions/tachiyomi-zh.picacomic-v1.4.8.jar",
            lang = "zh",
            displayName = "Tachiyomi: Picacomic",
            sourceIds = listOf("1", "2"),
            sourceNames = listOf("哔咔漫画", "哔咔漫画 备用"),
            loaded = true,
            loadError = null,
        )
        val json = WireCodec.installedExtensionToJson(dto)
        assertEquals(dto, WireCodec.jsonToInstalledExtension(json))
    }

    @Test
    fun failedExtensionCarriesItsLoadError() {
        val dto = InstalledExtensionDto(
            packageName = "eu.kanade.tachiyomi.extension.en.komga",
            versionName = "1.6.76",
            versionCode = 0,
            fileName = "komga.jar",
            path = "C:/data/extensions/komga.jar",
            lang = "en",
            displayName = null,
            sourceIds = emptyList(),
            sourceNames = emptyList(),
            loaded = false,
            loadError = "VerifyError: Expecting a stackmap frame",
        )
        val parsed = WireCodec.jsonToInstalledExtension(WireCodec.installedExtensionToJson(dto))
        assertFalse(parsed.loaded)
        assertEquals("VerifyError: Expecting a stackmap frame", parsed.loadError)
    }

    @Test
    fun installResultRoundTripsSuccessAndFailureCodes() {
        val success = ExtensionInstallResultDto(
            ok = true,
            code = ExtensionInstallCode.UPGRADED,
            message = "已升级 1.4.8 → 9.9.9",
            packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
            versionName = "9.9.9",
            versionCode = 99,
            fileName = "tachiyomi-zh.picacomic-v9.9.9.jar",
            previousVersionName = "1.4.8",
            addedSources = listOf("哔咔漫画"),
            warnings = listOf("旧版本文件未能删除"),
        )
        assertEquals(success, WireCodec.jsonToInstallResult(WireCodec.installResultToJson(success)))

        val failure = ExtensionInstallResultDto(
            ok = false,
            code = ExtensionInstallCode.CLASS_LOAD_FAILED,
            message = "扩展无法实例化：komga.jar",
        )
        val parsed = WireCodec.jsonToInstallResult(WireCodec.installResultToJson(failure))
        assertEquals(ExtensionInstallCode.CLASS_LOAD_FAILED, parsed.code)
        assertFalse(parsed.ok)
        assertTrue(parsed.addedSources.isEmpty())
    }

    @Test
    fun unknownInstallCodeDegradesSafely() {
        val json = WireCodec.installResultToJson(
            ExtensionInstallResultDto(false, ExtensionInstallCode.INSTALLED, "x"),
        ).toMutableMap()
        json["code"] = kotlinx.serialization.json.JsonPrimitive("SOMETHING_NEW")
        val parsed = WireCodec.jsonToInstallResult(kotlinx.serialization.json.JsonObject(json))
        assertEquals(ExtensionInstallCode.INTERNAL_ERROR, parsed.code)
    }

    @Test
    fun uninstallResultRoundTrips() {
        val dto = ExtensionUninstallResultDto(
            ok = true,
            code = ExtensionUninstallCode.UNINSTALLED,
            message = "已卸载",
            packageName = "eu.kanade.tachiyomi.extension.zh.copymanga",
            removedFiles = listOf("tachiyomi-zh.copymanga-v1.4.79.jar"),
            removedSources = listOf("拷贝漫画"),
        )
        assertEquals(dto, WireCodec.jsonToUninstallResult(WireCodec.uninstallResultToJson(dto)))
    }

    @Test
    fun installAndUninstallParamsCarryThePathAndPackage() {
        val install = WireCodec.installParams("C:/Users/test/Downloads/ext.apk")
        assertEquals("C:/Users/test/Downloads/ext.apk", install.requireString("filePath"))

        val uninstall = WireCodec.uninstallParams("eu.kanade.tachiyomi.extension.zh.picacomic")
        assertEquals(
            "eu.kanade.tachiyomi.extension.zh.picacomic",
            uninstall.requireString("packageName"),
        )
    }

    @Test
    fun emptyResultFieldsDecodeToDefaults() {
        val parsed = WireCodec.jsonToInstallResult(kotlinx.serialization.json.buildJsonObject { })
        assertFalse(parsed.ok)
        assertEquals(ExtensionInstallCode.INTERNAL_ERROR, parsed.code)
        assertNull(parsed.packageName)
        assertEquals(0L, parsed.versionCode)
    }
}
