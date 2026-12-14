package app.shiori.sourcehost.native.extension

import app.shiori.sourcehost.api.ExtensionInstallCode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/**
 * A failure the installer can name precisely. Every throw site picks the code the UI will show
 * ("文件损坏" / "manifest 缺失" / "dex 转换失败" / "类加载失败" / "版本冲突"), never a generic error.
 */
class ExtensionInstallException(
    val code: ExtensionInstallCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Values written into the jar's `META-INF/MANIFEST.MF` by the installer (T22).
 *
 * A jar produced by dex2jar carries no metadata, and a user-picked jar may carry none either.
 * Writing these attributes makes an installed extension self-describing: the loader can report
 * the package/version without depending on the file name, and a later install can detect a
 * duplicate/downgrade even if someone renames the file.
 *
 * They mirror the APK manifest's `tachiyomi.extension.*` metadata, which stays the source of
 * truth when an APK is installed.
 */
object ExtensionManifestKeys {
    const val PACKAGE = "Tachiyomi-Extension-Package"
    const val VERSION = "Tachiyomi-Extension-Version"
    const val VERSION_CODE = "Tachiyomi-Extension-Version-Code"
    const val CLASS = "Tachiyomi-Extension-Class"
    const val LANG = "Tachiyomi-Extension-Lang"
    const val NAME = "Tachiyomi-Extension-Name"
}

/**
 * Who an extension jar is: package, version, entry class and the human label.
 *
 * [entryClass] is optional because a user-picked jar may not have one; the loader then scans the
 * jar's classes for `CatalogueSource` implementations (the pre-T22 behaviour).
 */
data class ExtensionIdentity(
    val packageName: String,
    val versionName: String,
    val versionCode: Long = 0,
    val lang: String? = null,
    val displayName: String? = null,
    val entryClass: String? = null,
) {
    /** Package relative to `eu.kanade.tachiyomi.extension.<lang>.`, e.g. `zh.copymanga`. */
    val tachiyomiId: String
        get() {
            val normalized = packageName.removePrefix(PREFIX)
            return if (normalized != packageName) normalized else packageName
        }

    /** Short package (`copymanga`), used by the file name convention. */
    val shortName: String
        get() = tachiyomiId.substringAfter('.', tachiyomiId)

    /**
     * File name used in the extension directory. Follows the existing Suwayomi/Tachiyomi
     * convention observed in `%LOCALAPPDATA%\Tachidesk\extensions`:
     *
     *   `tachiyomi-<lang>.<short>-v<version>.jar`   (e.g. `tachiyomi-zh.picacomic-v1.4.8.jar`)
     *
     * For packages outside the Tachiyomi layout it degrades to `tachiyomi-<package>-v<version>.jar`
     * (illegal file-name characters replaced) so nothing is ever named un-predictably.
     */
    fun fileName(): String {
        val version = versionName.removePrefix("v").ifBlank { "0" }
        val idPart = if (lang != null && packageName.startsWith("$PREFIX$lang.")) {
            "$lang.${shortName}"
        } else {
            packageName
        }
        val safe = idPart.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
            .joinToString("")
        return "tachiyomi-$safe-v$version.jar"
    }

    fun toManifestAttributes(): Map<String, String> = buildMap {
        put(ExtensionManifestKeys.PACKAGE, packageName)
        put(ExtensionManifestKeys.VERSION, versionName)
        if (versionCode > 0) put(ExtensionManifestKeys.VERSION_CODE, versionCode.toString())
        lang?.let { put(ExtensionManifestKeys.LANG, it) }
        displayName?.let { put(ExtensionManifestKeys.NAME, it) }
        entryClass?.let { put(ExtensionManifestKeys.CLASS, it) }
    }

    companion object {
        const val PREFIX = "eu.kanade.tachiyomi.extension."

        fun fromApk(manifest: AndroidManifestParser.Result): ExtensionIdentity {
            val pkg = manifest.packageName
                ?: throw ExtensionInstallException(
                    ExtensionInstallCode.MANIFEST_INVALID,
                    "AndroidManifest.xml 缺少 package 属性",
                )
            val version = manifest.versionName
                ?: manifest.versionCode?.toString()
                ?: throw ExtensionInstallException(
                    ExtensionInstallCode.MANIFEST_INVALID,
                    "AndroidManifest.xml 缺少 versionName/versionCode",
                )
            return ExtensionIdentity(
                packageName = pkg,
                versionName = version,
                versionCode = manifest.versionCode ?: 0,
                lang = manifest.lang,
                displayName = manifest.displayName,
                entryClass = manifest.entryClass,
            )
        }

        /** Reads the Tachiyomi attributes an installer wrote, if any. */
        fun fromJarManifest(attributes: Map<String, String>, fallbackFile: Path): ExtensionIdentity? {
            val pkg = attributes[ExtensionManifestKeys.PACKAGE]?.takeIf { it.isNotBlank() } ?: return null
            val fileNameStem = fallbackFile.fileName.toString().removeSuffix(".jar")
            val version = attributes[ExtensionManifestKeys.VERSION]?.takeIf { it.isNotBlank() }
                ?: fileNameStem.substringAfterLast('-', "0").takeIf { it.isNotBlank() }
                ?: "0"
            return ExtensionIdentity(
                packageName = pkg,
                versionName = version,
                versionCode = attributes[ExtensionManifestKeys.VERSION_CODE]?.toLongOrNull() ?: 0,
                lang = attributes[ExtensionManifestKeys.LANG]?.takeIf { it.isNotBlank() }
                    ?: AndroidManifestParser.extensionLang(pkg),
                displayName = attributes[ExtensionManifestKeys.NAME]?.takeIf { it.isNotBlank() },
                entryClass = attributes[ExtensionManifestKeys.CLASS]?.takeIf { it.isNotBlank() },
            )
        }

        /**
         * Best-effort identity of a jar already in the directory that carries no Tachiyomi
         * manifest attributes (all pre-T22 jars, e.g. `base(5)-v1.6.87.jar`).
         *
         * This is intentionally only a *guess*: it is used for display and for grouping, never as
         * proof for deleting files. `packageName` is the name part of the file, so a pre-existing
         * jar can never collide with a real Android package.
         */
        fun fromFileName(file: Path): ExtensionIdentity? {
            val stem = file.fileName.toString().removeSuffix(".jar")
            val dash = stem.lastIndexOf('-')
            if (dash <= 0) return ExtensionIdentity(
                packageName = stem,
                versionName = "0",
            )
            val namePart = stem.substring(0, dash)
            val version = stem.substring(dash + 1)
            val normalized = namePart.removePrefix("tachiyomi-")
            val lang = if (normalized != namePart) normalized.substringBefore('.') else null
            val pkg = if (lang != null) "$PREFIX$normalized" else normalized
            return ExtensionIdentity(
                packageName = pkg,
                versionName = version,
                lang = lang,
                displayName = null,
            )
        }
    }
}

/** Version ordering for install decisions; `versionCode` wins when both sides have one. */
object ExtensionVersions {

    fun compare(a: String, b: String): Int {
        val left = tokenize(a)
        val right = tokenize(b)
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val l = left.getOrNull(index) ?: "0"
            val r = right.getOrNull(index) ?: "0"
            val lNum = l.toLongOrNull()
            val rNum = r.toLongOrNull()
            val result = when {
                lNum != null && rNum != null -> lNum.compareTo(rNum)
                else -> l.compareTo(r, ignoreCase = true)
            }
            if (result != 0) return result
        }
        return 0
    }

    fun isSame(aVersion: String, aCode: Long, bVersion: String, bCode: Long): Boolean =
        if (aCode > 0 && bCode > 0) aCode == bCode else compare(aVersion, bVersion) == 0

    fun isNewer(candidateVersion: String, candidateCode: Long, currentVersion: String, currentCode: Long): Boolean =
        if (candidateCode > 0 && currentCode > 0) {
            candidateCode > currentCode
        } else {
            compare(candidateVersion, currentVersion) > 0
        }

    private fun tokenize(version: String): List<String> {
        val trimmed = version.trim().removePrefix("v").removePrefix("V")
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split('.', '-', '_', '+').filter { it.isNotEmpty() }
    }
}

/** Jar-level operations shared by the installer and the loader. */
object ExtensionJars {

    /** Tachiyomi attributes from `META-INF/MANIFEST.MF`; empty when the jar has no manifest. */
    fun readManifestAttributes(jar: Path): Map<String, String> {
        if (!Files.isRegularFile(jar)) return emptyMap()
        return try {
            JarFile(jar.toFile()).use { file ->
                val manifest = file.manifest ?: return emptyMap()
                manifest.mainAttributes.entries.associate { (key, value) ->
                    key.toString() to value.toString()
                }
            }
        } catch (_: IOException) {
            emptyMap()
        }
    }

    /**
     * T51/H5: true when the jar literally contains `binaryName` (`a.b.C` -> `a/b/C.class`).
     *
     * Used to vet an entry class recovered from a sibling `.apk`: a stray or renamed APK must not
     * be able to point the loader at a class this jar does not carry.
     */
    fun hasClassEntry(jar: Path, binaryName: String): Boolean {
        val entryName = binaryName.replace('.', '/') + ".class"
        return try {
            JarFile(jar.toFile()).use { file -> file.getEntry(entryName) != null }
        } catch (_: IOException) {
            false
        }
    }

    /** True when the jar has at least one `.class` entry. */
    fun hasClasses(jar: Path): Boolean = try {
        JarFile(jar.toFile()).use { file ->
            file.entries().asSequence().any { it.name.endsWith(".class") && !it.isDirectory }
        }
    } catch (_: IOException) {
        false
    }

    /** Sequential copy of [source] into [target] with the given manifest attributes. */
    fun rewriteWithManifest(
        source: Path,
        target: Path,
        attributes: Map<String, String>,
        /** Extra entries (e.g. the extension icon) appended after the original jar content. */
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ) {
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            attributes.forEach { (key, value) ->
                mainAttributes[Attributes.Name(key)] = value
            }
        }
        Files.newOutputStream(target).use { output ->
            JarOutputStream(output, manifest).use { jar ->
                val seen = HashSet<String>()
                JarInputStream(Files.newInputStream(source)).use { input ->
                    var entry: ZipEntry? = input.nextJarEntry
                    while (entry != null) {
                        val name = entry.name
                        val skip = name.equals("META-INF/MANIFEST.MF", ignoreCase = true) ||
                            isSignatureEntry(name) ||
                            !seen.add(name)
                        if (!skip) {
                            val copy = ZipEntry(name)
                            if (entry.time >= 0) copy.time = entry.time
                            jar.putNextEntry(copy)
                            if (!entry.isDirectory) input.copyTo(jar)
                            jar.closeEntry()
                        }
                        entry = input.nextJarEntry
                    }
                }
                for ((name, bytes) in extraEntries) {
                    if (!seen.add(name)) continue
                    jar.putNextEntry(ZipEntry(name))
                    jar.write(bytes)
                    jar.closeEntry()
                }
            }
        }
    }

    private fun isSignatureEntry(name: String): Boolean {
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val simple = name.substringAfterLast('/').uppercase()
        return simple.endsWith(".SF") || simple.endsWith(".RSA") || simple.endsWith(".DSA") ||
            simple.startsWith("SIG-")
    }
}

