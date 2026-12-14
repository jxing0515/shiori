package tachiyomi.core.common.preference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * T3 acceptance for the SharedPreferences replacement: values written by one
 * JvmPreferenceStore instance (one "app run") are read back by a fresh instance created on
 * the same file (the next "app run"), with the same Preference<T> API the rest of Komikku uses.
 */
class JvmPreferenceStoreTest {

    @Test
    fun `preferences survive a simulated restart`(@TempDir dir: File) {
        val file = File(dir, "config/preferences.json")

        val firstRun = JvmPreferenceStore(file)
        firstRun.getString("theme", "light").set("dark")
        firstRun.getLong("last_opened_manga", 0).set(42L)
        firstRun.getInt("library_columns", 0).set(5)
        firstRun.getFloat("reader_zoom", 1f).set(1.75f)
        firstRun.getBoolean("incognito", false).set(true)
        firstRun.getStringSet("pinned_sources", emptySet()).set(setOf("1", "7"))

        assertTrue(file.isFile, "preference file must be written to disk")

        val secondRun = JvmPreferenceStore(file)
        assertEquals("dark", secondRun.getString("theme", "light").get())
        assertEquals(42L, secondRun.getLong("last_opened_manga", 0).get())
        assertEquals(5, secondRun.getInt("library_columns", 0).get())
        assertEquals(1.75f, secondRun.getFloat("reader_zoom", 1f).get())
        assertEquals(true, secondRun.getBoolean("incognito", false).get())
        assertEquals(setOf("1", "7"), secondRun.getStringSet("pinned_sources", emptySet()).get())
    }

    @Test
    fun `defaults keys and deletes behave like SharedPreferences`(@TempDir dir: File) {
        val store = JvmPreferenceStore(File(dir, "preferences.json"))
        val pref = store.getInt("missing", 7)

        assertEquals(7, pref.get())
        assertFalse(pref.isSet())

        pref.set(9)
        assertTrue(pref.isSet())
        assertEquals(9, pref.get())

        pref.delete()
        assertFalse(pref.isSet())
        assertEquals(7, pref.get())
    }

    @Test
    fun `enum and long-list helpers round-trip through the store`(@TempDir dir: File) {
        val store = JvmPreferenceStore(File(dir, "preferences.json"))

        store.getEnum("sort", TriState.DISABLED).set(TriState.ENABLED_IS)
        store.getLongArray("reading_order", listOf(3L, 1L, 2L)).set(listOf(9L, 8L))

        val reloaded = JvmPreferenceStore(File(dir, "preferences.json"))
        assertEquals(TriState.ENABLED_IS, reloaded.getEnum("sort", TriState.DISABLED).get())
        assertEquals(listOf(9L, 8L), reloaded.getLongArray("reading_order", emptyList()).get())
    }

    @Test
    fun `logcat facade writes through the desktop logger`() {
        val lines = mutableListOf<String>()
        val sink: (String) -> Unit = { lines += it }
        shiori.log.JvmLog.addSink(sink)
        try {
            "JvmPreferenceStoreTest".logcat(message = { "desktop logcat works" })
        } finally {
            shiori.log.JvmLog.removeSink(sink)
        }
        assertTrue(lines.any { it.contains("desktop logcat works") }, "log line was: $lines")
    }
}
