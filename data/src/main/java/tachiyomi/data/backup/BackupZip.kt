package tachiyomi.data.backup

import java.io.BufferedOutputStream
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Zip I/O for T25.
 *
 * - writing goes to `<name>.tmp` next to the destination and is moved into place with
 *   `ATOMIC_MOVE` (fallback: replace), mirroring the download engine's atomic-write rule;
 * - reading never extracts to disk — known entries are read into memory, so a zip containing
 *   absolute paths or `..` entries cannot write outside the data directory. Such names are still
 *   rejected so a broken export is reported instead of silently ignored.
 */
internal object BackupZip {

        fun write(destination: File, entries: Map<String, ByteArray>) {
        val target = destination.absoluteFile
        val parent = target.parentFile
            ?: throw BackupException("无法写入备份文件：目标路径没有父目录 $destination")
        parent.mkdirs()
        if (!parent.isDirectory) {
            throw BackupException("无法写入备份文件：目录不存在且无法创建 $parent")
        }

        val temp = File(parent, "${target.name}.tmp")
        try {
            ZipOutputStream(BufferedOutputStream(Files.newOutputStream(temp.toPath()), 64 * 1024)).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name).apply { time = System.currentTimeMillis() })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            moveIntoPlace(temp, target)
        } catch (t: Throwable) {
            deleteTempFile(temp)
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (t is BackupException) throw t
            throw BackupException("写入备份文件失败：${t.message}", t)
        }
    }

    /**
     * Reads the known entries of [file] into memory and validates the container itself.
     *
     * @return entry name → raw UTF-8 bytes, only for [BackupFormat.REQUIRED_ENTRIES] (README is
     *   ignored on purpose: it is informational).
     */
    fun read(file: File): Map<String, ByteArray> {
        if (!file.isFile) throw BackupFormatException("备份文件不存在：${file.absolutePath}")
        if (file.length() == 0L) throw BackupFormatException("备份文件为空：${file.name}")

        val entries = LinkedHashMap<String, ByteArray>()
        try {
            ZipFile(file).use { zip ->
                validateEntryNames(zip)
                var total = 0L
                for (name in BackupFormat.REQUIRED_ENTRIES) {
                    val entry = zip.getEntry(name)
                        ?: throw BackupFormatException(
                            "zip 内缺少 $name，这不是一个完整的 Shiori 备份文件（或文件已损坏）。",
                        )
                    if (entry.size > BackupFormat.MAX_ENTRY_BYTES) {
                        throw BackupFormatException("$name 体积超过上限（${BackupFormat.MAX_ENTRY_BYTES} 字节），拒绝导入。")
                    }
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (bytes.size > BackupFormat.MAX_ENTRY_BYTES) {
                        throw BackupFormatException("$name 体积超过上限（${BackupFormat.MAX_ENTRY_BYTES} 字节），拒绝导入。")
                    }
                    total += bytes.size
                    if (total > BackupFormat.MAX_TOTAL_BYTES) {
                        throw BackupFormatException("zip 解压后总体积超过上限（${BackupFormat.MAX_TOTAL_BYTES} 字节），拒绝导入。")
                    }
                    entries[name] = bytes
                }
            }
        } catch (e: Exception) {
            when (e) {
                is BackupException -> throw e
                is ZipException -> throw BackupFormatException("无法读取 zip：${e.message}", e)
                else -> throw BackupFormatException("无法读取备份文件：${e.message}", e)
            }
        }
        return entries
    }

    private fun deleteTempFile(file: File) {
        // Best effort: a leftover .tmp is harmless and gets overwritten on the next export.
        runCatching { java.nio.file.Files.deleteIfExists(file.toPath()) }
    }

    private fun validateEntryNames(zip: ZipFile) {
        val allowed = BackupFormat.EXPORTED_ENTRIES.toSet()
        for (entry in zip.entries()) {
            val name = entry.name
            if (name.isEmpty() || name.startsWith("/") || name.startsWith("\\") ||
                name.contains("..") || name.contains(':') || name.contains('\\')
            ) {
                throw BackupFormatException("zip 内存在非法条目名 '$name'，拒绝导入。")
            }
            // Unknown entries are tolerated (forward-compatible), but known ones must not be directories.
            if (name in allowed && entry.isDirectory) {
                throw BackupFormatException("zip 内条目 '$name' 是目录，不是文件，拒绝导入。")
            }
        }
    }

    private fun moveIntoPlace(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
