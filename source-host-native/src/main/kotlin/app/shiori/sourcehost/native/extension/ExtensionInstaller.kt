package app.shiori.sourcehost.native.extension

import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionUninstallCode
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.native.ExtensionLoader
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.io.path.name

/**
 * Install, upgrade and uninstall extension packages from the UI (T22).
 *
 * Contract:
 *  - **Only the extension directory is written.** Conversion output, staged jar and the final jar
 *    all live there; no temp directory outside it is used.
 *  - **No half-installed file survives a failure**: everything is produced as `.tmp` (never
 *    matching `*.jar`, so a concurrent scan cannot pick it up), verified by loading it, and only
 *    then moved into place with an atomic rename.
 *  - **No host restart**: after a successful commit the callback reloads [ExtensionLoader] in the
 *    same JVM; the UI only needs to re-read the source list.
 *  - **Distinguishable failures**: [ExtensionInstallCode] names the stage that failed.
 *
 * Conflict policy (explicit, per Android package name — not per file name):
 *  - same version already installed  → [ExtensionInstallCode.ALREADY_INSTALLED], nothing written;
 *  - installed version is newer      → [ExtensionInstallCode.DOWNGRADE_REJECTED], nothing written;
 *  - candidate is newer              → [ExtensionInstallCode.UPGRADED], the new jar replaces every
 *    jar of the same package (old versions are deleted; multiple versions never coexist);
 *  - no such package                 → [ExtensionInstallCode.INSTALLED].
 */
class ExtensionInstaller(
    private val extensionsDir: Path,
    private val loader: ExtensionLoader,
    /** Reloads the loader in place and returns the new state (the host's hot reload). */
    private val reload: () -> ExtensionLoader.LoadResult,
    /** Closes the loader's jar handles so files can be replaced/deleted (Windows locks them). */
    private val closeLoaders: () -> Unit = { loader.close() },
    private val dexToolsDir: Path? = null,
) {

    /** Inventory for the UI: one entry per Android package, newest version first. */
    fun installed(result: ExtensionLoader.LoadResult): List<InstalledExtensionDto> =
        result.jars
            .groupBy { it.identity?.packageName ?: it.jar.name }
            .map { (packageName, jars) ->
                val sorted = jars.sortedWith { a, b ->
                    -ExtensionVersions.compare(
                        b.identity?.versionName ?: "0",
                        a.identity?.versionName ?: "0",
                    )
                }
                val primary = sorted.first()
                val allSources = jars.flatMap { it.sources }
                val error = jars.firstNotNullOfOrNull { it.error }
                val identity = primary.identity
                InstalledExtensionDto(
                    packageName = identity?.packageName ?: packageName,
                    versionName = identity?.versionName ?: "0",
                    versionCode = identity?.versionCode ?: 0,
                    fileName = primary.jar.name,
                    path = primary.jar.toAbsolutePath().normalize().toString(),
                    lang = identity?.lang ?: AndroidManifestParser.extensionLang(identity?.packageName),
                    displayName = identity?.displayName,
                    sourceIds = allSources.map { it.dto.id },
                    sourceNames = allSources.map { it.dto.name },
                    isConfigurable = allSources.any { it.dto.isConfigurable },
                    iconUrl = allSources.firstNotNullOfOrNull { it.dto.iconUrl },
                    loaded = error == null && allSources.isNotEmpty(),
                    loadError = error,
                )
            }
            .sortedBy { it.packageName.lowercase() }

    fun install(filePath: String): ExtensionInstallResultDto {
        val source = Path.of(filePath).toAbsolutePath().normalize()
        val extension = source.name.substringAfterLast('.', "").lowercase()
        return try {
            when (extension) {
                "apk" -> installApk(source)
                "jar" -> installJar(source)
                else -> failure(
                    ExtensionInstallCode.UNSUPPORTED_FORMAT,
                    "只支持 .apk 与 .jar：${source.name}",
                )
            }
        } catch (e: ExtensionInstallException) {
            return failure(e.code, e.message ?: e.code.name, e)
        } catch (e: Dex2JarConverter.ConversionException) {
            return failure(e.code, e.message ?: e.code.name, e)
        } catch (e: Throwable) {
            return failure(
                ExtensionInstallCode.INTERNAL_ERROR,
                "安装时发生未预期错误：${e::class.java.simpleName}: ${e.message}",
                e,
            )
        }
    }

    fun uninstall(packageName: String): ExtensionUninstallResultDto {
        val targets = jarFiles().filter { jar ->
            loader.identityOf(jar)?.packageName == packageName
        }
        if (targets.isEmpty()) {
            return ExtensionUninstallResultDto(
                ok = false,
                code = ExtensionUninstallCode.NOT_FOUND,
                message = "没有找到包名为 $packageName 的扩展",
                packageName = packageName,
            )
        }
        val sourcesBefore = reload().sources
            .filter { it.jar in targets }
            .map { it.dto.name }
            .distinct()
        val removed = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        // Windows keeps a loaded jar locked; drop the class loaders before deleting.
        closeLoaders()
        for (jar in targets) {
            try {
                Files.deleteIfExists(jar)
                removed += jar.name
            } catch (e: Throwable) {
                warnings += "删除 ${jar.name} 失败：${e::class.java.simpleName}: ${e.message}"
            }
        }
        val after = reload()
        val stillLoaded = after.sources.any { it.identity?.packageName == packageName }
        return if (removed.isEmpty() || stillLoaded) {
            ExtensionUninstallResultDto(
                ok = false,
                code = ExtensionUninstallCode.IO_ERROR,
                message = "卸载 $packageName 未完成：$warnings",
                packageName = packageName,
                removedFiles = removed,
            )
        } else {
            ExtensionUninstallResultDto(
                ok = true,
                code = ExtensionUninstallCode.UNINSTALLED,
                message = "已卸载 $packageName（${removed.joinToString(", ")}）" +
                    if (warnings.isEmpty()) "" else "；${warnings.joinToString("; ")}",
                packageName = packageName,
                removedFiles = removed,
                removedSources = sourcesBefore,
            )
        }
    }

    // --- install paths --------------------------------------------------------------------

    private fun installApk(source: Path): ExtensionInstallResultDto {
        requireReadable(source, "APK")
        val manifest = readApkManifest(source)
        val identity = ExtensionIdentity.fromApk(manifest)
        return commit(source, identity, isApk = true, warnings = mutableListOf<String>().apply {
            if (manifest.entryClass == null) {
                add("APK 未声明 tachiyomi.extension.class；安装时退回类扫描")
            }
        })
    }

    private fun installJar(source: Path): ExtensionInstallResultDto {
        requireReadable(source, "jar")
        if (!ExtensionJars.hasClasses(source)) {
            throw ExtensionInstallException(
                ExtensionInstallCode.FILE_CORRUPT,
                "jar 内没有 .class 文件：${source.name}",
            )
        }
        val attributes = ExtensionJars.readManifestAttributes(source)
        val identity = ExtensionIdentity.fromJarManifest(attributes, source)
            ?.copy(entryClass = attributes[ExtensionManifestKeys.CLASS]?.takeIf { it.isNotBlank() })
            ?: jarIdentityFromFileName(source)
        return commit(source, identity, isApk = false, warnings = mutableListOf())
    }

    /**
     * The jar manifest is authoritative (T22 writes it). Pre-T22 jars carry no such metadata;
     * their file name (`tachiyomi-<lang>.<pkg>-v<version>.jar`) is accepted so existing user
     * libraries keep working. Anything else is a manifest error, not a guess.
     */
    private fun jarIdentityFromFileName(source: Path): ExtensionIdentity {
        val stem = source.name.removeSuffix(".jar")
        val dash = stem.lastIndexOf('-')
        if (dash <= 0 || stem.substring(dash + 1).isBlank()) {
            throw ExtensionInstallException(
                ExtensionInstallCode.MANIFEST_MISSING,
                "jar 的 META-INF/MANIFEST.MF 没有 Tachiyomi-Extension-* 元数据，" +
                    "文件名也不符合 tachiyomi-<lang>.<包名>-v<版本>.jar：${source.name}",
            )
        }
        val namePart = stem.substring(0, dash)
        val version = stem.substring(dash + 1)
        val normalized = namePart.removePrefix("tachiyomi-")
        val lang = if (normalized != namePart) normalized.substringBefore('.') else null
        val packageName = if (lang != null) {
            "${ExtensionIdentity.PREFIX}$normalized"
        } else {
            namePart
        }
        return ExtensionIdentity(
            packageName = packageName,
            versionName = version,
            lang = lang,
        )
    }

    private fun readApkManifest(source: Path): AndroidManifestParser.Result {
        val zip = try {
            ZipFile(source.toFile())
        } catch (e: ZipException) {
            throw ExtensionInstallException(
                ExtensionInstallCode.FILE_CORRUPT,
                "APK 不是有效的 zip：${source.name}（${e.message}）",
                e,
            )
        }
        zip.use { file ->
            val names = file.entries().asSequence().map { it.name }.toList()
            if (!names.contains("AndroidManifest.xml")) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.MANIFEST_MISSING,
                    "APK 缺少 AndroidManifest.xml：${source.name}",
                )
            }
            if (names.none { it.matches(Regex("classes\\d*\\.dex")) }) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.MANIFEST_INVALID,
                    "APK 缺少 classes.dex（没有可转换的字节码）：${source.name}",
                )
            }
            val bytes = file.getInputStream(file.getEntry("AndroidManifest.xml")).use { it.readBytes() }
            return try {
                AndroidManifestParser.parse(bytes)
            } catch (e: AndroidManifestParser.AxmlException) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.MANIFEST_INVALID,
                    "AndroidManifest.xml 解析失败：${e.message}",
                    e,
                )
            }
        }
    }

    /**
     * Shared tail: conflict decision -> staged conversion/copy -> verify -> atomic commit ->
     * old-version cleanup -> hot reload. Staging files are always removed.
     */
    private fun commit(
        source: Path,
        identity: ExtensionIdentity,
        isApk: Boolean,
        warnings: MutableList<String>,
    ): ExtensionInstallResultDto {
        Files.createDirectories(extensionsDir)
        val current = currentPackages()[identity.packageName]
        if (current != null) {
            val currentIdentity = current.identity
            if (currentIdentity != null) {
                if (ExtensionVersions.isSame(
                        identity.versionName,
                        identity.versionCode,
                        currentIdentity.versionName,
                        currentIdentity.versionCode,
                    )
                ) {
                    return ExtensionInstallResultDto(
                        ok = false,
                        code = ExtensionInstallCode.ALREADY_INSTALLED,
                        message = "已安装相同版本（${currentIdentity.versionName}）：${current.jar.name}；未写入任何文件",
                        packageName = identity.packageName,
                        versionName = identity.versionName,
                        versionCode = identity.versionCode,
                        fileName = current.jar.name,
                    )
                }
                if (!ExtensionVersions.isNewer(
                        identity.versionName,
                        identity.versionCode,
                        currentIdentity.versionName,
                        currentIdentity.versionCode,
                    )
                ) {
                    return ExtensionInstallResultDto(
                        ok = false,
                        code = ExtensionInstallCode.DOWNGRADE_REJECTED,
                        message = "已安装更新或相同版本（${currentIdentity.versionName}），拒绝安装 ${identity.versionName}",
                        packageName = identity.packageName,
                        versionName = identity.versionName,
                        versionCode = identity.versionCode,
                        fileName = current.jar.name,
                        previousVersionName = currentIdentity.versionName,
                    )
                }
            }
        }
        val previousVersion = current?.identity?.versionName

        val token = UUID.randomUUID().toString().take(8)
        val staged = extensionsDir.resolve(".install-$token.stage.tmp")
        val converted = extensionsDir.resolve(".install-$token.dex.tmp")
        var committedTarget: Path? = null
        try {
            val attributes = identity.toManifestAttributes()
            // T29: carry the extension icon inside the installed jar so it survives without the
            // original APK (dex2jar output never contains res/).
            val icon = ExtensionIconExtractor.fromPackage(source, isApk = isApk)
            if (icon.found) {
                warnings += "已嵌入扩展图标（${icon.origin}）"
            } else {
                warnings += "未嵌入扩展图标：${icon.origin}"
            }
            val extraEntries = icon.bytes?.let { bytes ->
                mapOf(ExtensionIconExtractor.EMBEDDED_ENTRY to bytes)
            }.orEmpty()
            if (isApk) {
                Dex2JarConverter.convert(source, converted, dexToolsDir)
                if (!ExtensionJars.hasClasses(converted)) {
                    throw ExtensionInstallException(
                        ExtensionInstallCode.DEX_CONVERSION_FAILED,
                        "dex2jar 输出没有 .class：${source.name}",
                    )
                }
                ExtensionJars.rewriteWithManifest(converted, staged, attributes, extraEntries)
            } else {
                ExtensionJars.rewriteWithManifest(source, staged, attributes, extraEntries)
            }
            if (!ExtensionJars.hasClasses(staged)) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.CLASS_LOAD_FAILED,
                    "转换后的 jar 没有可加载的类：${source.name}",
                )
            }
            // Verify before anything in the directory changes: a broken extension must not
            // replace a working one, and no staged file may survive.
            val verified = loader.verify(staged, identity)

            val target = extensionsDir.resolve(identity.fileName())
            closeLoaders()
            try {
                moveAtomically(staged, target)
            } catch (e: Throwable) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.IO_ERROR,
                    "写入扩展目录失败（${target.name}）：${e::class.java.simpleName}: ${e.message}",
                    e,
                )
            }
            committedTarget = target
            // Reload now: proves the new jar yields sources in this same JVM. If it does not,
            // roll back before touching the old files.
            val afterCommit = reload()
            val targetSources = afterCommit.sources.filter { it.jar == target }
            if (targetSources.isEmpty()) {
                val failure = afterCommit.jars.firstOrNull { it.jar == target }?.error
                Files.deleteIfExists(target)
                committedTarget = null
                reload()
                throw ExtensionInstallException(
                    ExtensionInstallCode.CLASS_LOAD_FAILED,
                    "安装后扩展未能加载${if (failure == null) "" else "：$failure"}；已回滚",
                )
            }
            // Remove every other jar of this package (old versions never coexist with the new one).
            closeLoaders()
            val stale = jarFiles().filter { jar ->
                jar != target && loader.identityOf(jar)?.packageName == identity.packageName
            }
            for (jar in stale) {
                try {
                    Files.deleteIfExists(jar)
                } catch (e: Throwable) {
                    warnings += "旧版本文件 ${jar.name} 未能删除：${e::class.java.simpleName}: ${e.message}"
                }
            }
            val finalState = reload()
            val finalSources = finalState.sources.filter { it.jar == target }
            return ExtensionInstallResultDto(
                ok = true,
                code = if (previousVersion == null) ExtensionInstallCode.INSTALLED else ExtensionInstallCode.UPGRADED,
                message = buildString {
                    append(if (previousVersion == null) "安装成功" else "已升级 ${previousVersion} → ${identity.versionName}")
                    append("：${identity.packageName}")
                    if (verified.sourceNames.isNotEmpty()) {
                        append("（源：").append(verified.sourceNames.joinToString(", ")).append("）")
                    }
                    if (warnings.isNotEmpty()) append("；").append(warnings.joinToString("; "))
                },
                packageName = identity.packageName,
                versionName = identity.versionName,
                versionCode = identity.versionCode,
                fileName = target.name,
                previousVersionName = previousVersion,
                addedSources = finalSources.map { it.dto.name }.distinct(),
                warnings = warnings.toList(),
            )
        } catch (e: ExtensionInstallException) {
            return failure(e.code, e.message ?: e.code.name, e)
        } catch (e: Throwable) {
            return failure(
                ExtensionInstallCode.INTERNAL_ERROR,
                "安装时发生未预期错误：${e::class.java.simpleName}: ${e.message}",
                e,
            )
        } finally {
            runCatching { Files.deleteIfExists(staged) }
            runCatching { Files.deleteIfExists(converted) }
        }
    }

    // --- helpers --------------------------------------------------------------------------

    private fun currentPackages(): Map<String, ExtensionLoader.JarState> {
        val state = reload()
        return state.jars
            .filter { it.identity != null }
            .groupBy { it.identity!!.packageName }
            .mapValues { (_, jars) ->
                jars.maxWithOrNull { a, b ->
                    val ai = a.identity!!
                    val bi = b.identity!!
                    if (ai.versionCode > 0 && bi.versionCode > 0) {
                        ai.versionCode.compareTo(bi.versionCode)
                    } else {
                        ExtensionVersions.compare(ai.versionName, bi.versionName)
                    }
                }!!
            }
    }

    private fun jarFiles(): List<Path> = Files.list(extensionsDir).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", true) }
            // T51/H3: the loader no longer skips `base.jar` by name (it can be a real extension —
            // on this machine NHentai), so uninstall/stale-cleanup must see it too. What is not an
            // extension jar is decided by content in ExtensionLoader.loadSources().
            .sorted()
            .toList()
    }

    private fun requireReadable(source: Path, kind: String) {
        if (!Files.isRegularFile(source)) {
            throw ExtensionInstallException(
                ExtensionInstallCode.FILE_CORRUPT,
                "$kind 文件不存在或不是普通文件：$source",
            )
        }
        if (Files.size(source) == 0L) {
            throw ExtensionInstallException(ExtensionInstallCode.FILE_CORRUPT, "$kind 文件为空：${source.name}")
        }
        if (!Files.isReadable(source)) {
            throw ExtensionInstallException(ExtensionInstallCode.FILE_CORRUPT, "$kind 文件不可读：${source.name}")
        }
    }

    private fun moveAtomically(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            // Same directory, but the filesystem refused an atomic rename (e.g. network share).
            // A same-volume move still resolves to a rename on Windows; fall back to replace.
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun failure(
        code: ExtensionInstallCode,
        message: String,
        cause: Throwable? = null,
    ): ExtensionInstallResultDto = ExtensionInstallResultDto(
        ok = false,
        code = code,
        message = if (cause == null) message else "$message（${cause::class.java.simpleName}）",
    )
}



