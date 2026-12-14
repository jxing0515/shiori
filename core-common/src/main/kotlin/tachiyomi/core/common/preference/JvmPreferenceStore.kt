package tachiyomi.core.common.preference

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop replacement for upstream `AndroidPreferenceStore` (SharedPreferences).
 *
 * Semantics kept: typed `Preference<T>` handles, `isSet()/delete()/defaultValue()`,
 * a `changes()` Flow that emits on every write of the same key, and `getAll()`.
 * Storage is one human-readable JSON object (ADR-0001 D4: SharedPreferences ->
 * `%APPDATA%\Shiori\config\preferences.json`), written atomically
 * (temp file + `ATOMIC_MOVE`) so a crash can't truncate it.
 *
 * All access is single-process and guarded by [lock]; the desktop UI owns one instance
 * (see `:desktop` wiring).
 */
class JvmPreferenceStore(
    private val file: File,
) : PreferenceStore {

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val lock = Any()
    private val values = ConcurrentHashMap<String, JsonElement>()

    private val changeEvents = MutableSharedFlow<String?>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    @Volatile
    private var loaded = false

    override fun getString(key: String, defaultValue: String): Preference<String> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element -> element?.jsonPrimitive?.contentOrNull ?: defaultValue },
            write = { value -> JsonPrimitive(value) },
        )

    override fun getLong(key: String, defaultValue: Long): Preference<Long> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element -> element?.jsonPrimitive?.longOrNull ?: defaultValue },
            write = { value -> JsonPrimitive(value) },
        )

    override fun getInt(key: String, defaultValue: Int): Preference<Int> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element -> element?.jsonPrimitive?.intOrNull ?: defaultValue },
            write = { value -> JsonPrimitive(value) },
        )

    override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element -> element?.jsonPrimitive?.floatOrNull ?: defaultValue },
            write = { value -> JsonPrimitive(value) },
        )

    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element -> element?.jsonPrimitive?.booleanOrNull ?: defaultValue },
            write = { value -> JsonPrimitive(value) },
        )

    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element ->
                (element as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet()
                    ?: defaultValue
            },
            write = { value -> JsonArray(value.map { JsonPrimitive(it) }) },
        )

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element ->
                val raw = element?.jsonPrimitive?.contentOrNull ?: return@JvmPreference defaultValue
                runCatching { deserializer(raw) }.getOrDefault(defaultValue)
            },
            write = { value -> JsonPrimitive(serializer(value)) },
        )

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): Preference<T> =
        JvmPreference(
            key = key,
            defaultValue = defaultValue,
            read = { element ->
                val raw = element?.jsonPrimitive?.intOrNull ?: return@JvmPreference defaultValue
                runCatching { deserializer(raw) }.getOrDefault(defaultValue)
            },
            write = { value -> JsonPrimitive(serializer(value)) },
        )

    override fun getAll(): Map<String, *> {
        ensureLoaded()
        return values.toMap()
    }

    /**
     * T25: the values as plain JSON, for the local backup exporter.
     *
     * Returns a sorted copy so the same preferences always serialize identically. Unlike [getAll]
     * the element types are preserved (booleans stay booleans, numbers stay numbers), which is what
     * makes `preferences.json` inside a backup readable and restorable without a schema.
     */
    fun snapshot(): Map<String, JsonElement> {
        ensureLoaded()
        return values.toSortedMap()
    }

    /**
     * T25: writes values back after a restore.
     *
     * @param overwrite `true` replaces the whole preference file (overwrite mode); `false` only
     *   adds keys that do not exist yet (merge mode).
     */
    fun importValues(values: Map<String, JsonElement>, overwrite: Boolean) {
        var changed = false
        synchronized(lock) {
            ensureLoadedLocked()
            if (overwrite) {
                if (this.values.keys != values.keys || this.values.any { (key, value) -> values[key] != value }) {
                    this.values.clear()
                    this.values.putAll(values)
                    changed = true
                }
            } else {
                values.forEach { (key, value) ->
                    if (!this.values.containsKey(key)) {
                        this.values[key] = value
                        changed = true
                    }
                }
            }
            if (changed) persistLocked()
        }
        if (changed) changeEvents.tryEmit(null)
    }

    /** T25: whether the backing JSON file exists (used to restore a pristine pre-import state). */
    fun dataFileExists(): Boolean = file.isFile

    /**
     * T25: restores an in-memory snapshot after a failed import, deleting the file again when it did
     * not exist before the import started.
     */
    fun restoreValues(values: Map<String, JsonElement>, fileExisted: Boolean) {
        synchronized(lock) {
            ensureLoadedLocked()
            this.values.clear()
            this.values.putAll(values)
            if (!fileExisted && values.isEmpty()) {
                file.delete()
            } else {
                persistLocked()
            }
        }
        changeEvents.tryEmit(null)
    }

    internal fun read(key: String): JsonElement? {
        ensureLoaded()
        return values[key]
    }

    internal fun write(key: String, element: JsonElement?) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (element == null) {
                values.remove(key)
            } else {
                values[key] = element
            }
            persistLocked()
        }
        changeEvents.tryEmit(key)
    }

    internal fun contains(key: String): Boolean {
        ensureLoaded()
        return values.containsKey(key)
    }

    internal fun keyChanges(): Flow<String?> = changeEvents.filter { true }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) { ensureLoadedLocked() }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        file.parentFile?.mkdirs()
        val parsed = if (file.isFile) {
            runCatching { json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject }
                .getOrNull()
        } else {
            null
        }
        parsed?.forEach { (k, v) -> values[k] = v }
        loaded = true
    }

    private fun persistLocked() {
        file.parentFile?.mkdirs()
        val snapshot = JsonObject(values.toSortedMap())
        val text = json.encodeToString(JsonObject.serializer(), snapshot)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        runCatching {
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.onFailure {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private inner class JvmPreference<T>(
        private val key: String,
        private val defaultValue: T,
        private val read: (JsonElement?) -> T,
        private val write: (T) -> JsonElement,
    ) : Preference<T> {

        override fun key(): String = key

        override fun get(): T {
            val element = this@JvmPreferenceStore.read(key)
            return runCatching { read(element) }.getOrDefault(defaultValue)
        }

        override fun set(value: T) {
            this@JvmPreferenceStore.write(key, write(value))
        }

        override fun isSet(): Boolean = this@JvmPreferenceStore.contains(key)

        override fun delete() {
            this@JvmPreferenceStore.write(key, null)
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> =
            keyChanges()
                .filter { it == key || it == null }
                .onStart { emit("ignition") }
                .map { get() }

        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            changes().stateIn(scope, SharingStarted.Eagerly, get())
    }
}
