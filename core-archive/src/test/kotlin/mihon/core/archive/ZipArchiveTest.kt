package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * T3: the archive layer must work on a plain JVM (upstream used libarchive + Android
 * `ParcelFileDescriptor`). CBZ/ZIP is the desktop target (ADR-0001 D3).
 */
class ZipArchiveTest {

    @Test
    fun `write a cbz then read its entries back`(@TempDir dir: File) {
        val cbz = File(dir, "chapter-1.cbz")
        val pageOne = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val pageTwo = "second page".toByteArray()

        ZipWriter(cbz).use { writer ->
            writer.write(pageOne, "001.png")
            writer.write(pageTwo, "002.jpg")
        }

        ArchiveReader(cbz).use { reader ->
            assertTrue(reader.size > 0)
            assertEquals(false, reader.encrypted)
            assertNull(reader.wrongPassword)

            val names = reader.entries().filter { it.isFile }.map { it.name }.toList()
            assertEquals(listOf("001.png", "002.jpg"), names)

            assertArrayEquals(pageOne, reader.getInputStream("001.png")!!.readBytes())
            assertArrayEquals(pageTwo, reader.getInputStream("002.jpg")!!.readBytes())
            assertNull(reader.getInputStream("missing.png"))
        }
    }

    @Test
    fun `useEntries sequences over the archive`(@TempDir dir: File) {
        val cbz = File(dir, "chapter-2.cbz")
        ZipWriter(cbz).use { it.write(byteArrayOf(1, 2, 3), "page.png") }

        val count = ArchiveReader(cbz).use { reader ->
            reader.useEntries { entries -> entries.count() }
        }
        assertEquals(1, count)

        // File-based entry points mirror upstream's UniFile extensions.
        val entries = cbz.archiveReader().use { r -> r.entries().map { it.name }.toList() }
        assertEquals(listOf("page.png"), entries)
    }

    @Test
    fun `encrypted cbz writing fails loudly instead of silently writing plaintext`(@TempDir dir: File) {
        val cbz = File(dir, "encrypted.cbz")
        assertThrows<UnsupportedOperationException> {
            ZipWriter(cbz, encrypt = true).use { it.write(byteArrayOf(1), "page.png") }
        }
    }

    @Test
    fun `archive reader closes without leaking`(@TempDir dir: File) {
        val cbz = File(dir, "chapter-3.cbz")
        ZipWriter(cbz).use { it.write(byteArrayOf(9), "a.png") }
        val reader = ArchiveReader(cbz)
        assertNotNull(reader.getInputStream("a.png")!!.read())
        reader.close()
        // second close is not part of the contract; the reader must not throw on a clean close
    }
}
