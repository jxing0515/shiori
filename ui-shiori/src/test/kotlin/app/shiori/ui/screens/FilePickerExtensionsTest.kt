package app.shiori.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T9 — the file-picker extension list is parsed from the dialog's `extension` argument.
 *
 * The historical contract is one extension; the backup import needs two (`.zip` for a Shiori
 * backup, `.tachibk` for an official Komikku backup), so implementations accept a comma/pipe
 * separated list. These assertions cover the exact forms the desktop host and the screen use.
 */
class FilePickerExtensionsTest {

    @Test
    fun `two extensions are parsed into both patterns`() {
        assertEquals(listOf("zip", "tachibk"), parseFilePickerExtensions("zip,tachibk"))
        assertEquals(listOf("zip", "tachibk"), parseFilePickerExtensions("zip, tachibk"))
        assertEquals(listOf("zip", "tachibk"), parseFilePickerExtensions("zip|tachibk"))
        assertEquals(listOf("zip", "tachibk"), parseFilePickerExtensions(".ZIP | Tachibk"))
    }

    @Test
    fun `a single extension keeps its historical meaning`() {
        assertEquals(listOf("zip"), parseFilePickerExtensions("zip"))
        assertEquals(listOf("zip"), parseFilePickerExtensions("ZIP"))
    }

    @Test
    fun `blanks duplicates and dots are normalised away`() {
        assertEquals(listOf("zip", "tachibk"), parseFilePickerExtensions(" zip , tachibk , zip "))
        assertEquals(listOf("zip"), parseFilePickerExtensions(".zip"))
        assertEquals(emptyList<String>(), parseFilePickerExtensions(null))
        assertEquals(emptyList<String>(), parseFilePickerExtensions(""))
        assertEquals(emptyList<String>(), parseFilePickerExtensions(" , "))
    }
}
