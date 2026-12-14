package app.shiori.sourcehost.ipc

import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceEntryDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateCode
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T23 wire mapping: the whole settings tree (groups, choices, values, diagnostics) round-trips. */
class WireCodecPreferenceTest {

    private fun sampleScreen(): ExtensionPreferenceScreenDto = ExtensionPreferenceScreenDto(
        sourceId = "6696312508930833206",
        sourceName = "拷贝漫画",
        supported = true,
        preferences = listOf(
            ExtensionPreferenceDto(
                key = null,
                type = ExtensionPreferenceType.GROUP,
                title = "网络",
                children = listOf(
                    ExtensionPreferenceDto(
                        key = "v2.pref.web_view_link",
                        type = ExtensionPreferenceType.LIST,
                        title = "WebView 链接",
                        summary = "站点",
                        defaultValue = "www.copy4000.com",
                        value = "www.mangacopy.com",
                        entries = listOf(
                            ExtensionPreferenceEntryDto("www.copy4000.com", "www.copy4000.com(大陸專線4)"),
                            ExtensionPreferenceEntryDto("www.mangacopy.com", "www.mangacopy.com(國際服)"),
                        ),
                    ),
                    ExtensionPreferenceDto(
                        key = "v2.key.show_manga_comments",
                        type = ExtensionPreferenceType.BOOLEAN,
                        title = "顯示漫畫總評",
                        value = "false",
                        defaultValue = "false",
                    ),
                ),
            ),
            ExtensionPreferenceDto(
                key = "v2.key.tags",
                type = ExtensionPreferenceType.MULTI_SELECT,
                title = "标签",
                values = listOf("action", "romance"),
                defaultValues = listOf("action"),
                entries = listOf(
                    ExtensionPreferenceEntryDto("action", "动作"),
                    ExtensionPreferenceEntryDto("romance", "恋爱"),
                ),
            ),
            ExtensionPreferenceDto(
                key = "v2.key.user_agent",
                type = ExtensionPreferenceType.TEXT,
                title = "User-Agent",
                value = "Mozilla/5.0",
            ),
        ),
        diagnostics = listOf("跳过不支持的偏好类型：com.example.Custom key=custom"),
    )

    @Test
    fun settingsScreenRoundTripsGroupsChoicesAndValues() {
        val screen = sampleScreen()
        val parsed = WireCodec.jsonToExtensionPreferenceScreen(
            WireCodec.extensionPreferenceScreenToJson(screen),
        )
        assertEquals(screen, parsed)
        val group = parsed.preferences.first()
        assertEquals(ExtensionPreferenceType.GROUP, group.type)
        assertNull(group.key)
        val list = group.children.first { it.key == "v2.pref.web_view_link" }
        assertEquals("www.mangacopy.com", list.value)
        assertEquals(2, list.entries.size)
        assertEquals("www.mangacopy.com(國際服)", list.entries[1].label)
        val multi = parsed.preferences.first { it.type == ExtensionPreferenceType.MULTI_SELECT }
        assertEquals(listOf("action", "romance"), multi.values)
        assertEquals(listOf("action"), multi.defaultValues)
        assertEquals(1, parsed.diagnostics.size)
    }

    @Test
    fun unsupportedScreenRoundTripsReadOnlyReason() {
        val screen = ExtensionPreferenceScreenDto.unsupported("42", "某源", "扩展没有设置项")
        val parsed = WireCodec.jsonToExtensionPreferenceScreen(
            WireCodec.extensionPreferenceScreenToJson(screen),
        )
        assertFalse(parsed.supported)
        assertEquals("扩展没有设置项", parsed.readOnlyReason)
        assertTrue(parsed.preferences.isEmpty())
    }

    @Test
    fun updateResultCarriesTheRefreshedScreen() {
        val update = ExtensionPreferenceUpdateDto(
            ok = true,
            code = ExtensionPreferenceUpdateCode.UPDATED,
            message = "已保存 v2.pref.web_view_link",
            screen = sampleScreen(),
        )
        assertEquals(
            update,
            WireCodec.jsonToExtensionPreferenceUpdate(WireCodec.extensionPreferenceUpdateToJson(update)),
        )
    }

    @Test
    fun failedUpdateWithoutScreenRoundTrips() {
        val update = ExtensionPreferenceUpdateDto(
            ok = false,
            code = ExtensionPreferenceUpdateCode.INVALID_VALUE,
            message = "列表项 v2.pref.web_view_link 的取值 'x' 不在 entryValues 中",
        )
        val parsed = WireCodec.jsonToExtensionPreferenceUpdate(WireCodec.extensionPreferenceUpdateToJson(update))
        assertFalse(parsed.ok)
        assertEquals(ExtensionPreferenceUpdateCode.INVALID_VALUE, parsed.code)
        assertNull(parsed.screen)
    }

    @Test
    fun unknownPreferenceTypeDegradesToUnknown() {
        val json = WireCodec.extensionPreferenceToJson(
            ExtensionPreferenceDto(key = "k", type = ExtensionPreferenceType.TEXT, title = "t"),
        )
        val withUnknown = kotlinx.serialization.json.JsonObject(
            json.toMutableMap().apply {
                put("type", kotlinx.serialization.json.JsonPrimitive("FUTURE_TYPE"))
            },
        )
        assertEquals(ExtensionPreferenceType.UNKNOWN, WireCodec.jsonToExtensionPreference(withUnknown).type)
    }

    @Test
    fun setPreferenceParamsOmitNullFields() {
        val withValue = WireCodec.setPreferenceParams("42", "k", "v", null)
        assertEquals("v", withValue.requireString("value"))
        assertNull(withValue.optionalStringList("values"))

        val withValues = WireCodec.setPreferenceParams("42", "k", null, listOf("a", "b"))
        assertNull(withValues.optionalString("value"))
        assertEquals(listOf("a", "b"), withValues.optionalStringList("values"))
        assertEquals("42", withValues.requireString("sourceId"))
        assertEquals("k", withValues.requireString("key"))
    }

    @Test
    fun installedExtensionCarriesConfigurableFlag() {
        val dto = app.shiori.sourcehost.api.InstalledExtensionDto(
            packageName = "eu.kanade.tachiyomi.extension.zh.copymanga",
            versionName = "1.4.79",
            versionCode = 0,
            fileName = "tachiyomi-zh.copymanga-v1.4.79.jar",
            path = "C:/data/extensions/tachiyomi-zh.copymanga-v1.4.79.jar",
            lang = "zh",
            displayName = "Tachiyomi: CopyManga",
            sourceIds = listOf("1"),
            sourceNames = listOf("拷贝漫画"),
            isConfigurable = true,
            loaded = true,
            loadError = null,
        )
        val parsed = WireCodec.jsonToInstalledExtension(WireCodec.installedExtensionToJson(dto))
        assertTrue(parsed.isConfigurable)
        assertEquals(dto, parsed)
    }
}
