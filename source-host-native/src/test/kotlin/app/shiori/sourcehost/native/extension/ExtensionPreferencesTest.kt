package app.shiori.sourcehost.native.extension

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateCode
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * T23: PreferenceScreen -> DTO mapping and value read/write, without AndroidCompat.
 *
 * `:android-compile-stubs` is on the test runtime classpath on purpose: it provides the
 * `Context`/`SharedPreferences` signatures, and the test supplies a small in-memory
 * implementation. The host itself uses AndroidCompat's real SharedPreferences.
 */
class ExtensionPreferencesTest {

    private val context = Context()

    /** Minimal SharedPreferences that records values and supports commit/apply. */
    private class FakePreferences(
        private val values: MutableMap<String, Any?> = mutableMapOf(),
        var commitResult: Boolean = true,
    ) : SharedPreferences {
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
                apply { pending[key] = values?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                if (!commitResult) return false
                if (clearAll) values.clear()
                removals.forEach { values.remove(it) }
                values.putAll(pending)
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }

    /** Dynamic proxy implementing both interfaces: a CatalogueSource that is Configurable. */
    private fun configurableSource(
        preferences: SharedPreferences,
        setup: (PreferenceScreen) -> Unit,
    ): CatalogueSource {
        val handler = InvocationHandler { _, method, args ->
            when (method.name) {
                "getId" -> 42L
                "getName" -> "测试源"
                "getSourcePreferences" -> preferences
                "setupPreferenceScreen" -> {
                    setup(args[0] as PreferenceScreen)
                    Unit
                }
                "hashCode" -> System.identityHashCode(this)
                "equals" -> false
                "toString" -> "FakeConfigurableSource"
                else -> defaultValue(method)
            }
        }
        return Proxy.newProxyInstance(
            ConfigurableSource::class.java.classLoader,
            arrayOf(CatalogueSource::class.java, ConfigurableSource::class.java),
            handler,
        ) as CatalogueSource
    }

    private fun plainSource(): CatalogueSource {
        val handler = InvocationHandler { _, method, _ ->
            when (method.name) {
                "getId" -> 7L
                "getName" -> "无设置源"
                "hashCode" -> 7
                "equals" -> false
                "toString" -> "FakeSource"
                else -> defaultValue(method)
            }
        }
        return Proxy.newProxyInstance(
            CatalogueSource::class.java.classLoader,
            arrayOf(CatalogueSource::class.java),
            handler,
        ) as CatalogueSource
    }

    private fun defaultValue(method: Method): Any? = when (method.returnType) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }

    private fun fullScreen(screen: PreferenceScreen) {
        val category = PreferenceCategory(context).apply { title = "网络" }
        category.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = "enabled"
                title = "启用"
                summary = "开关"
                defaultValue = true
                isChecked = true
            },
        )
        category.addPreference(
            ListPreference(context).apply {
                key = "domain"
                title = "站点"
                defaultValue = "a"
                entries = arrayOf("站点 A", "站点 B")
                entryValues = arrayOf("a", "b")
            },
        )
        screen.addPreference(category)
        screen.addPreference(
            EditTextPreference(context).apply {
                key = "token"
                title = "令牌"
                defaultValue = "none"
            },
        )
        screen.addPreference(
            MultiSelectListPreference(context).apply {
                key = "tags"
                title = "标签"
                entries = arrayOf("动作", "恋爱")
                entryValues = arrayOf("action", "romance")
                defaultValue = setOf("action")
            },
        )
    }

    @Test
    fun mapsAllCommonPreferenceTypesWithCurrentValues() {
        val preferences = FakePreferences(
            mutableMapOf(
                "enabled" to false,
                "domain" to "b",
                "token" to "secret",
                "tags" to setOf("action", "romance"),
            ),
        )
        val source = configurableSource(preferences, ::fullScreen)
        val screen = ExtensionPreferences(context).read(source)

        assertTrue(screen.supported)
        assertEquals("42", screen.sourceId)
        assertEquals("测试源", screen.sourceName)
        val group = screen.preferences.first()
        assertEquals(ExtensionPreferenceType.GROUP, group.type)
        assertEquals("网络", group.title)

        val enabled = group.children.first { it.key == "enabled" }
        assertEquals(ExtensionPreferenceType.BOOLEAN, enabled.type)
        assertEquals("false", enabled.value)
        assertEquals("true", enabled.defaultValue)

        val domain = group.children.first { it.key == "domain" }
        assertEquals(ExtensionPreferenceType.LIST, domain.type)
        assertEquals("b", domain.value)
        assertEquals(listOf("a", "b"), domain.entries.map { it.value })
        assertEquals(listOf("站点 A", "站点 B"), domain.entries.map { it.label })

        val token = screen.preferences.first { it.key == "token" }
        assertEquals(ExtensionPreferenceType.TEXT, token.type)
        assertEquals("secret", token.value)

        val tags = screen.preferences.first { it.key == "tags" }
        assertEquals(ExtensionPreferenceType.MULTI_SELECT, tags.type)
        assertEquals(listOf("action", "romance"), tags.values)
        assertEquals(setOf("action"), tags.defaultValues.toSet())
    }

    @Test
    fun missingValuesFallBackToDefaults() {
        val source = configurableSource(FakePreferences(), ::fullScreen)
        val screen = ExtensionPreferences(context).read(source)

        val enabled = screen.preferences.first().children.first { it.key == "enabled" }
        assertEquals("true", enabled.value)
        val domain = screen.preferences.first().children.first { it.key == "domain" }
        assertEquals("a", domain.value)
        val tags = screen.preferences.first { it.key == "tags" }
        assertEquals(listOf("action"), tags.values)
    }

    @Test
    fun extensionWithoutPreferencesIsUnsupported() {
        val source = configurableSource(FakePreferences()) { /* empty screen */ }
        val screen = ExtensionPreferences(context).read(source)
        assertFalse(screen.supported)
        assertTrue(screen.preferences.isEmpty())
        assertNotNull(screen.readOnlyReason)
    }

    @Test
    fun nonConfigurableSourceIsUnsupported() {
        val screen = ExtensionPreferences(context).read(plainSource())
        assertFalse(screen.supported)
        assertTrue(screen.readOnlyReason!!.contains("ConfigurableSource"))
    }

    @Test
    fun unknownPreferenceTypeIsSkippedAndReported() {
        val source = configurableSource(FakePreferences()) { screen ->
            screen.addPreference(
                object : Preference(context) {
                    init {
                        key = "custom"
                        title = "自定义"
                    }
                },
            )
            screen.addPreference(
                SwitchPreferenceCompat(context).apply {
                    key = "ok"
                    title = "正常项"
                },
            )
        }
        val result = ExtensionPreferences(context).read(source)

        assertTrue(result.supported)
        assertNull(result.preferences.firstOrNull { it.key == "custom" })
        assertNotNull(result.preferences.firstOrNull { it.key == "ok" })
        assertTrue(result.diagnostics.any { it.contains("不支持的偏好类型") && it.contains("custom") })
    }

    @Test
    fun listPreferenceWithoutEntryValuesIsSkippedWithDiagnostic() {
        val source = configurableSource(FakePreferences()) { screen ->
            screen.addPreference(
                ListPreference(context).apply {
                    key = "broken"
                    title = "缺选项"
                    entries = arrayOf("A")
                },
            )
            screen.addPreference(
                SwitchPreferenceCompat(context).apply { key = "ok" },
            )
        }
        val result = ExtensionPreferences(context).read(source)

        assertTrue(result.supported)
        assertNull(result.preferences.firstOrNull { it.key == "broken" })
        assertTrue(result.diagnostics.any { it.contains("broken") && it.contains("entryValues") })
    }

    @Test
    fun writesBooleanListTextAndMultiSelect() {
        val preferences = FakePreferences()
        val source = configurableSource(preferences, ::fullScreen)
        val store = ExtensionPreferences(context)

        val boolResult = store.write(source, "enabled", "false", null)
        assertTrue(boolResult.ok, boolResult.message)
        assertEquals(false, preferences.getBoolean("enabled", true))

        val listResult = store.write(source, "domain", "b", null)
        assertEquals(ExtensionPreferenceUpdateCode.UPDATED, listResult.code)
        assertEquals("b", preferences.getString("domain", null))

        val textResult = store.write(source, "token", "new-token", null)
        assertEquals(ExtensionPreferenceUpdateCode.UPDATED, textResult.code)
        assertEquals("new-token", preferences.getString("token", null))

        val multiResult = store.write(source, "tags", null, listOf("romance"))
        assertEquals(ExtensionPreferenceUpdateCode.UPDATED, multiResult.code)
        assertEquals(setOf("romance"), preferences.getStringSet("tags", null))

        // The returned snapshot reflects the new values.
        val refreshed = multiResult.screen!!
        assertEquals("false", refreshed.preferences.first().children.first { it.key == "enabled" }.value)
        assertEquals(listOf("romance"), refreshed.preferences.first { it.key == "tags" }.values)
    }

    @Test
    fun rejectsInvalidListValueWithoutWriting() {
        val preferences = FakePreferences()
        val source = configurableSource(preferences, ::fullScreen)
        val result = ExtensionPreferences(context).write(source, "domain", "not-a-choice", null)

        assertEquals(ExtensionPreferenceUpdateCode.INVALID_VALUE, result.code)
        assertFalse(result.ok)
        assertNull(preferences.getString("domain", null))
    }

    @Test
    fun rejectsInvalidMultiSelectSubset() {
        val source = configurableSource(FakePreferences(), ::fullScreen)
        val result = ExtensionPreferences(context).write(source, "tags", null, listOf("action", "unknown"))
        assertEquals(ExtensionPreferenceUpdateCode.INVALID_VALUE, result.code)
    }

    @Test
    fun rejectsBooleanWithNonBooleanValue() {
        val source = configurableSource(FakePreferences(), ::fullScreen)
        val result = ExtensionPreferences(context).write(source, "enabled", "yes", null)
        assertEquals(ExtensionPreferenceUpdateCode.INVALID_VALUE, result.code)
    }

    @Test
    fun unknownKeyIsReported() {
        val source = configurableSource(FakePreferences(), ::fullScreen)
        val result = ExtensionPreferences(context).write(source, "missing", "x", null)
        assertEquals(ExtensionPreferenceUpdateCode.UNKNOWN_KEY, result.code)
    }

    @Test
    fun failedCommitIsReportedAsIoError() {
        val preferences = FakePreferences(commitResult = false)
        val source = configurableSource(preferences, ::fullScreen)
        val result = ExtensionPreferences(context).write(source, "enabled", "false", null)
        assertEquals(ExtensionPreferenceUpdateCode.IO_ERROR, result.code)
    }

    @Test
    fun writingToNonConfigurableSourceIsRejected() {
        val result = ExtensionPreferences(context).write(plainSource(), "any", "x", null)
        assertEquals(ExtensionPreferenceUpdateCode.NOT_CONFIGURABLE, result.code)
    }

    @Test
    fun setupFailureDegradesToUnsupportedInsteadOfCrashing() {
        val source = configurableSource(FakePreferences()) { throw IllegalStateException("boom") }
        val result: ExtensionPreferenceScreenDto = ExtensionPreferences(context).read(source)
        assertFalse(result.supported)
        assertTrue(result.readOnlyReason!!.contains("boom"))
    }
}

