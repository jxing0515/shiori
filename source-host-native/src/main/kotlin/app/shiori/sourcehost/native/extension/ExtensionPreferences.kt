package app.shiori.sourcehost.native.extension

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceEntryDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateCode
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource

/**
 * Reads and writes an extension's own settings inside the host process (T23).
 *
 * The extension's `ConfigurableSource.setupPreferenceScreen(screen)` is executed here, with a real
 * `androidx.preference.PreferenceScreen` (the JVM implementation in `:source-api`). The resulting
 * tree is serialised into dependency-free DTOs; the UI process never sees an
 * `androidx.preference` type.
 *
 * Values are read from and written to `source.getSourcePreferences()` — the very
 * `source_<id>` SharedPreferences the extension reads in its request paths. AndroidCompat caches
 * one `SharedPreferences` instance per file in the process, so a write is immediately visible to
 * the extension's cached reference; the next request uses the new value without a host restart.
 *
 * Mapping degradation: an unknown `Preference` subclass, a key-less row that is not a group, and a
 * List/MultiSelect without `entryValues` are skipped and reported in `diagnostics`; they never
 * break the rest of the screen.
 */
class ExtensionPreferences(private val context: Context) {

    fun read(source: CatalogueSource): ExtensionPreferenceScreenDto {
        val sourceId = source.id.toString()
        val configurable = source as? ConfigurableSource
            ?: return ExtensionPreferenceScreenDto.unsupported(
                sourceId,
                source.name,
                "扩展没有设置项（未实现 ConfigurableSource）",
            )
        val diagnostics = mutableListOf<String>()
        val screen = try {
            buildScreen(configurable)
        } catch (t: Throwable) {
            return ExtensionPreferenceScreenDto.unsupported(
                sourceId,
                source.name,
                "读取扩展设置失败：${describe(t)}",
            )
        }
        val preferences = try {
            configurable.getSourcePreferences()
        } catch (t: Throwable) {
            return ExtensionPreferenceScreenDto.unsupported(
                sourceId,
                source.name,
                "无法访问扩展偏好存储：${describe(t)}",
            )
        }
        val tree = walk(screen, preferences, diagnostics)
        val editable = tree.any { it.hasEditableChild() }
        return ExtensionPreferenceScreenDto(
            sourceId = sourceId,
            sourceName = source.name,
            supported = editable,
            preferences = tree,
            diagnostics = diagnostics,
            readOnlyReason = if (editable) null else "扩展没有可编辑的设置项",
        )
    }

    fun write(
        source: CatalogueSource,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionPreferenceUpdateDto {
        val configurable = source as? ConfigurableSource
            ?: return failure(
                ExtensionPreferenceUpdateCode.NOT_CONFIGURABLE,
                "扩展没有设置项（未实现 ConfigurableSource）",
            )
        val diagnostics = mutableListOf<String>()
        val screen = try {
            buildScreen(configurable)
        } catch (t: Throwable) {
            return failure(ExtensionPreferenceUpdateCode.INTERNAL_ERROR, "读取扩展设置失败：${describe(t)}")
        }
        val preference = findByKey(screen, key)
            ?: return failure(ExtensionPreferenceUpdateCode.UNKNOWN_KEY, "扩展没有 key=$key 的设置项")
        val preferences = try {
            configurable.getSourcePreferences()
        } catch (t: Throwable) {
            return failure(ExtensionPreferenceUpdateCode.IO_ERROR, "无法访问扩展偏好存储：${describe(t)}")
        }

        val editor = preferences.edit()
        val invalid = run {
            when (preference) {
                is TwoStatePreference -> {
                    val parsed = value?.toBooleanStrictOrNull()
                        ?: return@run "开关项 $key 需要 \"true\"/\"false\""
                    editor.putBoolean(key, parsed)
                    null
                }
                is ListPreference -> {
                    val allowed = preference.entryValues?.map { it.toString() } ?: emptyList()
                    if (allowed.isEmpty()) return@run "列表项 $key 缺少 entryValues，无法写入"
                    if (value == null || value !in allowed) {
                        return@run "列表项 $key 的取值 '$value' 不在 entryValues 中"
                    }
                    editor.putString(key, value)
                    null
                }
                is EditTextPreference -> {
                    if (value == null) return@run "输入项 $key 需要文本值"
                    editor.putString(key, value)
                    null
                }
                is MultiSelectListPreference -> {
                    val allowed = preference.entryValues?.map { it.toString() } ?: emptyList()
                    if (allowed.isEmpty()) return@run "多选项 $key 缺少 entryValues，无法写入"
                    val selected = values ?: emptyList()
                    val unknown = selected.filter { it !in allowed }
                    if (unknown.isNotEmpty()) {
                        return@run "多选项 $key 的取值 ${unknown} 不在 entryValues 中"
                    }
                    editor.putStringSet(key, selected.toSet())
                    null
                }
                else -> return@run "设置项 $key 的类型无法写入（${preference.javaClass.simpleName}）"
            }
        }
        if (invalid != null) {
            return failure(ExtensionPreferenceUpdateCode.INVALID_VALUE, invalid)
        }
        val committed = try {
            editor.commit()
        } catch (t: Throwable) {
            return failure(ExtensionPreferenceUpdateCode.IO_ERROR, "写入扩展偏好失败：${describe(t)}")
        }
        if (!committed) {
            return failure(ExtensionPreferenceUpdateCode.IO_ERROR, "扩展偏好存储拒绝了写入（commit=false）")
        }
        return ExtensionPreferenceUpdateDto(
            ok = true,
            code = ExtensionPreferenceUpdateCode.UPDATED,
            message = "已保存 $key",
            screen = read(source),
        )
    }

    // --- building / walking ---------------------------------------------------------------

    private fun buildScreen(source: ConfigurableSource): PreferenceScreen {
        val screen = PreferenceScreen(context)
        source.setupPreferenceScreen(screen)
        return screen
    }

    private fun walk(
        group: PreferenceGroup,
        preferences: SharedPreferences,
        diagnostics: MutableList<String>,
    ): List<ExtensionPreferenceDto> = group.getPreferences().mapNotNull { preference ->
        mapPreference(preference, preferences, diagnostics)
    }

    private fun mapPreference(
        preference: Preference,
        sharedPreferences: SharedPreferences,
        diagnostics: MutableList<String>,
    ): ExtensionPreferenceDto? {
        val key = preference.key
        val title = preference.title?.toString()

        return when (preference) {
            is PreferenceGroup -> {
                val children = walk(preference, sharedPreferences, diagnostics)
                if (children.isEmpty() && title == null) {
                    diagnostics += "跳过空分组（无标题、无子项）"
                    null
                } else {
                    dto(preference, ExtensionPreferenceType.GROUP, children = children)
                }
            }
            is TwoStatePreference -> {
                if (key == null) {
                    diagnostics += "跳过无 key 的开关项：${title ?: "(无标题)"}"
                    null
                } else {
                    val value = sharedPreferences.getBoolean(key, booleanDefault(preference)).toString()
                    dto(preference, ExtensionPreferenceType.BOOLEAN, value = value)
                }
            }
            is ListPreference -> {
                if (key == null) {
                    diagnostics += "跳过无 key 的列表项：${title ?: "(无标题)"}"
                    null
                } else {
                    val entries = entriesOf(preference.entryValues, preference.entries)
                    if (entries == null) {
                        diagnostics += "跳过 $key：ListPreference 缺少 entryValues，无法映射可选项"
                        null
                    } else {
                        dto(
                            preference,
                            ExtensionPreferenceType.LIST,
                            value = sharedPreferences.getString(key, preference.defaultValue?.toString()),
                            entries = entries,
                        )
                    }
                }
            }
            is MultiSelectListPreference -> {
                if (key == null) {
                    diagnostics += "跳过无 key 的多选项：${title ?: "(无标题)"}"
                    null
                } else {
                    val entries = entriesOf(preference.entryValues, preference.entries)
                    if (entries == null) {
                        diagnostics += "跳过 $key：MultiSelectListPreference 缺少 entryValues，无法映射可选项"
                        null
                    } else {
                        val selected = sharedPreferences.getStringSet(key, setDefault(preference))
                            ?.sorted()
                            ?: emptyList()
                        dto(preference, ExtensionPreferenceType.MULTI_SELECT, values = selected, entries = entries)
                    }
                }
            }
            is EditTextPreference -> {
                if (key == null) {
                    diagnostics += "跳过无 key 的输入项：${title ?: "(无标题)"}"
                    null
                } else {
                    dto(
                        preference,
                        ExtensionPreferenceType.TEXT,
                        value = sharedPreferences.getString(key, preference.defaultValue?.toString()),
                    )
                }
            }
            else -> when {
                key != null -> {
                    diagnostics += "跳过不支持的偏好类型：${preference.javaClass.name} key=$key"
                    null
                }
                title != null -> {
                    // A plain Preference with only a title acts as a section header.
                    dto(preference, ExtensionPreferenceType.GROUP)
                }
                else -> null
            }
        }
    }

    private fun findByKey(group: PreferenceGroup, key: String): Preference? {
        for (preference in group.getPreferences()) {
            if (preference.key == key) return preference
            if (preference is PreferenceGroup) {
                findByKey(preference, key)?.let { return it }
            }
        }
        return null
    }

    // --- value helpers --------------------------------------------------------------------

    private fun dto(
        preference: Preference,
        type: ExtensionPreferenceType,
        value: String? = null,
        values: List<String> = emptyList(),
        entries: List<ExtensionPreferenceEntryDto> = emptyList(),
        children: List<ExtensionPreferenceDto> = emptyList(),
    ): ExtensionPreferenceDto = ExtensionPreferenceDto(
        key = preference.key,
        type = type,
        title = preference.title?.toString(),
        summary = preference.summary?.toString(),
        enabled = preference.isEnabled,
        visible = preference.isVisible,
        defaultValue = defaultText(preference),
        defaultValues = defaultValues(preference),
        value = value,
        values = values,
        entries = entries,
        children = children,
    )

    private fun entriesOf(
        entryValues: Array<CharSequence>?,
        entries: Array<CharSequence>?,
    ): List<ExtensionPreferenceEntryDto>? {
        if (entryValues == null || entryValues.isEmpty()) return null
        return entryValues.mapIndexed { index, value ->
            val label = entries?.getOrNull(index)?.toString() ?: value.toString()
            ExtensionPreferenceEntryDto(value = value.toString(), label = label)
        }
    }

    private fun defaultText(preference: Preference): String? {
        val raw = preference.defaultValue ?: return null
        return when (preference) {
            is TwoStatePreference -> booleanDefault(preference).toString()
            else -> raw.toString()
        }
    }

    private fun defaultValues(preference: Preference): List<String> = when (preference) {
        is MultiSelectListPreference -> setDefault(preference).sorted()
        else -> emptyList()
    }

    private fun booleanDefault(preference: TwoStatePreference): Boolean {
        val raw = preference.defaultValue
        return when (raw) {
            is Boolean -> raw
            is String -> raw.toBooleanStrictOrNull() ?: false
            else -> false
        }
    }

    private fun setDefault(preference: MultiSelectListPreference): Set<String> =
        (preference.defaultValue as? Set<*>)?.mapNotNull { it?.toString() }?.toSet() ?: emptySet()

    private fun ExtensionPreferenceDto.hasEditableChild(): Boolean = when (type) {
        ExtensionPreferenceType.BOOLEAN,
        ExtensionPreferenceType.LIST,
        ExtensionPreferenceType.TEXT,
        ExtensionPreferenceType.MULTI_SELECT,
        -> key != null
        ExtensionPreferenceType.GROUP,
        ExtensionPreferenceType.UNKNOWN,
        -> children.any { it.hasEditableChild() }
    }

    private fun failure(code: ExtensionPreferenceUpdateCode, message: String): ExtensionPreferenceUpdateDto =
        ExtensionPreferenceUpdateDto(ok = false, code = code, message = message)

    private fun describe(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return buildString {
            append(error::class.java.simpleName)
            error.message?.let { append(": ").append(it) }
            if (root !== error) append(" (root: ${root::class.java.simpleName}: ${root.message})")
        }
    }
}



