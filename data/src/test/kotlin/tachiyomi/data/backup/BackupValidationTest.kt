package tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.backup.BackupTestSupport.APP_VERSION
import tachiyomi.data.backup.BackupTestSupport.PREF_BOOLEAN
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * T25: a corrupt zip, an unknown backup format version or inconsistent content is refused with an
 * explicit reason — and, critically, refusing happens before anything is written.
 */
class BackupValidationTest {

    @Test
    fun `unsupported schema versions are refused with the found and supported version`(@TempDir dir: File) = runBlocking {
        val valid = createBackup(dir)
        listOf(0, 2, 99).forEach { version ->
            val tampered = File(dir, "schema-$version.zip")
            rewriteManifest(valid, tampered) { manifest ->
                JsonObject(manifest + ("schemaVersion" to JsonPrimitive(version)))
            }

            val layer = BackupTestSupport.open(File(dir, "target-$version"))
            try {
                val manager = layer.backupManager(APP_VERSION)

                val inspectError = expectFailure<BackupSchemaVersionException> { manager.inspect(tampered) }
                assertEquals(version, inspectError.found)
                assertEquals(BackupFormat.SCHEMA_VERSION, inspectError.supported)
                assertTrue(
                    inspectError.message!!.contains("schemaVersion=$version"),
                    "message must name the found version: ${inspectError.message}",
                )
                assertTrue(
                    inspectError.message!!.contains("只支持 schemaVersion=1"),
                    "message must name the supported version: ${inspectError.message}",
                )

                expectFailure<BackupSchemaVersionException> { manager.import(tampered, ImportMode.OVERWRITE) }
                assertEquals(
                    BackupTestSupport.DbCounts(0, 0, 0, 0, 0, 0, 0),
                    BackupTestSupport.counts(layer),
                    "a refused import must not write anything",
                )
            } finally {
                layer.close()
            }
        }
    }

    @Test
    fun `a different format marker is refused`(@TempDir dir: File) = runBlocking {
        val valid = createBackup(dir)
        val tampered = File(dir, "other-format.zip")
        rewriteManifest(valid, tampered) { manifest ->
            JsonObject(manifest + ("format" to JsonPrimitive("tachiyomi-backup")))
        }

        val ex = expectFailure<BackupFormatException> {
            BackupTestSupport.open(File(dir, "target")).use { it.backupManager(APP_VERSION).inspect(tampered) }
        }
        assertTrue(ex.message!!.contains("tachiyomi-backup"))
    }

    @Test
    fun `malformed JSON, count mismatches and unknown enum values are refused`(@TempDir dir: File) = runBlocking {
        val valid = createBackup(dir)
        val layer = BackupTestSupport.open(File(dir, "target"))
        try {
            val manager = layer.backupManager(APP_VERSION)

            val brokenJson = File(dir, "broken-json.zip")
            rewriteEntry(valid, brokenJson, BackupFormat.ENTRY_LIBRARY) { "{\"mangas\": [ this is not json" }
            val jsonError = expectFailure<BackupFormatException> { manager.inspect(brokenJson) }
            assertTrue(jsonError.message!!.contains("library.json"), jsonError.message)

            val wrongCounts = File(dir, "wrong-counts.zip")
            rewriteManifest(valid, wrongCounts) { manifest ->
                val counts = manifest.getValue("counts").jsonObject
                JsonObject(
                    manifest + ("counts" to JsonObject(counts + ("mangas" to JsonPrimitive(999)))),
                )
            }
            val countError = expectFailure<BackupFormatException> { manager.inspect(wrongCounts) }
            assertTrue(countError.message!!.contains("计数"), countError.message)

            val unknownStrategy = File(dir, "unknown-strategy.zip")
            rewriteEntry(valid, unknownStrategy, BackupFormat.ENTRY_LIBRARY) { text ->
                text.replace("ONLY_FETCH_ONCE", "SOMETIMES_MAYBE")
            }
            val strategyError = expectFailure<BackupFormatException> { manager.inspect(unknownStrategy) }
            assertTrue(strategyError.message!!.contains("SOMETIMES_MAYBE"), strategyError.message)

            // None of the refused files changed the database or the preference file.
            assertEquals(BackupTestSupport.DbCounts(0, 0, 0, 0, 0, 0, 0), BackupTestSupport.counts(layer))
        } finally {
            layer.close()
        }
    }

    @Test
    fun `files that are not a zip or miss an entry are refused`(@TempDir dir: File) = runBlocking {
        val notZip = File(dir, "not-a-zip.zip")
        notZip.writeText("this is a text file, not a zip", Charsets.UTF_8)
        BackupTestSupport.open(File(dir, "target-a")).use { layer ->
            val ex = expectFailure<BackupFormatException> {
                layer.backupManager(APP_VERSION).inspect(notZip)
            }
            assertTrue(ex.message!!.contains("zip"), ex.message)
        }

        val emptyFile = File(dir, "empty.zip")
        emptyFile.writeText("")
        BackupTestSupport.open(File(dir, "target-b")).use { layer ->
            val ex = expectFailure<BackupFormatException> {
                layer.backupManager(APP_VERSION).inspect(emptyFile)
            }
            assertTrue(ex.message!!.contains("为空"), ex.message)
        }

        val valid = createBackup(dir)
        val missing = File(dir, "missing-entry.zip")
        copyWithoutEntry(valid, missing, BackupFormat.ENTRY_HISTORY)
        BackupTestSupport.open(File(dir, "target-c")).use { layer ->
            val ex = expectFailure<BackupFormatException> {
                layer.backupManager(APP_VERSION).inspect(missing)
            }
            assertTrue(ex.message!!.contains(BackupFormat.ENTRY_HISTORY), ex.message)
        }
    }

    @Test
    fun `zips containing absolute entry names are refused`(@TempDir dir: File) = runBlocking {
        val valid = createBackup(dir)
        val malicious = File(dir, "absolute-entry.zip")
        addEntry(valid, malicious, "/etc/passwd", "root:x:0:0".toByteArray())

        BackupTestSupport.open(File(dir, "target")).use { layer ->
            val ex = expectFailure<BackupFormatException> {
                layer.backupManager(APP_VERSION).inspect(malicious)
            }
            assertTrue(ex.message!!.contains("非法条目"), ex.message)
        }
    }

    @Test
    fun `a failed validation leaves existing data and preferences untouched`(@TempDir dir: File) = runBlocking {
        val valid = createBackup(dir)
        val tampered = File(dir, "bad-schema.zip")
        rewriteManifest(valid, tampered) { JsonObject(it + ("schemaVersion" to JsonPrimitive(42))) }

        val layer = BackupTestSupport.open(File(dir, "target"))
        try {
            BackupTestSupport.seed(layer)
            val before = BackupTestSupport.rawSnapshot(layer)
            val beforePrefs = layer.preferences.snapshot()

            expectFailure<BackupSchemaVersionException> {
                layer.backupManager(APP_VERSION).import(tampered, ImportMode.OVERWRITE)
            }

            assertEquals(before, BackupTestSupport.rawSnapshot(layer))
            assertEquals(beforePrefs, layer.preferences.snapshot())
            assertTrue(layer.preferences.getBoolean(PREF_BOOLEAN, false).get())
        } finally {
            layer.close()
        }
    }

    // --- helpers ------------------------------------------------------------------------

    private suspend fun createBackup(dir: File): File {
        val source = BackupTestSupport.open(File(dir, "source"))
        try {
            BackupTestSupport.seed(source)
            val zip = File(dir, "valid.zip")
            source.backupManager(APP_VERSION).export(zip)
            return zip
        } finally {
            source.close()
        }
    }

    private fun rewriteManifest(source: File, target: File, transform: (JsonObject) -> JsonObject) {
        rewriteEntry(source, target, BackupFormat.ENTRY_MANIFEST) { text ->
            val manifest = BackupJson.parseToJsonElement(text).jsonObject
            BackupJson.encodeToString(JsonObject.serializer(), transform(manifest))
        }
    }

    private fun rewriteEntry(source: File, target: File, entryName: String, transform: (String) -> String) {
        val contents = readEntries(source)
        check(contents.containsKey(entryName)) { "entry $entryName missing" }
        contents[entryName] = transform(contents.getValue(entryName).toString(Charsets.UTF_8))
            .toByteArray(Charsets.UTF_8)
        writeEntries(target, contents)
    }

    private fun copyWithoutEntry(source: File, target: File, entryName: String) {
        val contents = readEntries(source)
        contents.remove(entryName)
        writeEntries(target, contents)
    }

    private fun addEntry(source: File, target: File, entryName: String, bytes: ByteArray) {
        val contents = readEntries(source)
        contents[entryName] = bytes
        writeEntries(target, contents)
    }

    private fun readEntries(zip: File): LinkedHashMap<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipFile(zip).use { zf ->
            zf.entries().toList().forEach { entry ->
                entries[entry.name] = zf.getInputStream(entry).readBytes()
            }
        }
        return entries
    }

    private fun writeEntries(target: File, entries: Map<String, ByteArray>) {
        target.parentFile?.mkdirs()
        ZipOutputStream(Files.newOutputStream(target.toPath())).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private suspend inline fun <reified T : Throwable> expectFailure(noinline block: suspend () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("expected ${T::class.simpleName} but got ${t.javaClass.name}: ${t.message}", t)
        }
        throw AssertionError("expected ${T::class.simpleName} but nothing was thrown")
    }
}
