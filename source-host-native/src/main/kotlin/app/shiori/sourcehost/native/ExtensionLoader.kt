package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.native.extension.AndroidManifestParser
import app.shiori.sourcehost.native.extension.ExtensionIdentity
import app.shiori.sourcehost.native.extension.ExtensionInstallException
import app.shiori.sourcehost.native.extension.ExtensionJars
import app.shiori.sourcehost.native.extension.ExtensionVersions
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.SourceFactory
import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.ZipFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/**
 * Loads extension jars from a directory and discovers the concrete `CatalogueSource`
 * implementations inside them.
 *
 * The class loader's parent is the host classpath, where Shiori's `:source-api` precedes
 * suwayomi.jar; extension bytecode therefore links against Shiori's JVM ABI while
 * `android.*` resolves to AndroidCompat. No Suwayomi ExtensionManager / DB is involved:
 * discovery is a plain jar scan.
 *
 * T22 additions (installation + hot reload):
 *  - each jar is loaded by its own [URLClassLoader], kept here so [close] releases the file
 *    handles (Windows keeps a loaded jar locked; an uninstall/upgrade must be able to delete it);
 *  - a jar's identity comes from `META-INF/MANIFEST.MF` (`Tachiyomi-Extension-*`, written by the
 *    installer), then from the file name (pre-T22 jars), so the UI can list package/version;
 *  - the manifest's `tachiyomi.extension.class` entry point is honoured first (and may be a
 *    `SourceFactory`), with the old full-class scan as fallback;
 *  - [verify] loads a *staged* jar before it is moved into place, so "cannot instantiate"
 *    (obfuscated / ABI-mismatched extension) fails the install instead of leaving a dead file.
 *
 * T51 additions (entry discovery + de-duplication, see `docs/tasks/T51-ext-loader.md`):
 *  - **entry class priority**: jar manifest `Tachiyomi-Extension-Class` → `AndroidManifest.xml` of
 *    a sibling `.apk` with the same stem (pre-T22 jars lost the metadata in APK → jar conversion) →
 *    `SourceFactory` scan → concrete `CatalogueSource` scan;
 *  - the jar manifest is still authoritative for package/version; only the entry class is borrowed
 *    from the APK, and only when that class actually exists inside the jar;
 *  - there is **no file-name skip** any more (`base.jar`): a jar that declares no
 *    `CatalogueSource`/`SourceFactory` at all is skipped by content, not by name;
 *  - only the stage that produced sources is instantiated: with a factory present the concrete
 *    classes are never constructed, so a source is created once (no double instantiation) and a
 *    source class without a no-arg constructor is no longer reported as a failure;
 *  - instantiation problems are "real failures" only when *no* entry class / factory / concrete
 *    class produced a source; otherwise they are downgraded to [JarState.warnings] / debug.
 */
class ExtensionLoader(
    private val extensionsDir: Path,
    /**
     * T29: maps a jar to a UI-loadable icon URI (host-side extraction + disk cache). Called once
     * per jar during discovery; failures must return null, never throw.
     */
    private val iconUrlResolver: ((Path, ExtensionIdentity?) -> String?)? = null,
) {

    data class Loaded(
        val jar: Path,
        val source: CatalogueSource,
        val dto: SourceDto,
        val identity: ExtensionIdentity? = null,
    )

    /** One jar in the extension directory, loaded or not. Drives the install/uninstall inventory. */
    data class JarState(
        val jar: Path,
        val identity: ExtensionIdentity?,
        val sources: List<Loaded>,
        val error: String?,
        /**
         * How the sources were discovered: `entry-class:<fqcn>`, `factory:<fqcn>`,
         * `scan`, or `skipped:no-catalogue-source`. `null` when the jar failed before discovery.
         */
        val loadedVia: String? = null,
        /** Where `identity.entryClass` came from: `jar-manifest` / `apk-manifest`; null when none. */
        val entryClassSource: String? = null,
        /**
         * Instantiation problems that did **not** stop this jar from yielding sources (e.g. a
         * factory-created source class that has no no-arg constructor). Debug level: never a
         * load failure. [LoadResult.warnings] carries the same entries prefixed with the jar name.
         */
        val warnings: List<String> = emptyList(),
    )

    data class LoadResult(
        val sources: List<Loaded>,
        val failures: List<String>,
        val duplicates: List<String> = emptyList(),
        val jars: List<JarState> = emptyList(),
        /**
         * T51/H2: debug-level notes collected while loading. A jar whose entry class/factory
         * produced sources never reports its instantiation noise as a failure; it lands here.
         */
        val warnings: List<String> = emptyList(),
    )

    /** Outcome of loading a staged jar before it is committed (install verification). */
    data class VerifyResult(
        val sourceNames: List<String>,
        val sourceIds: List<String>,
    )

    /** What one jar yielded: the sources, the route that found them, and debug notes. */
    private data class JarLoad(
        val sources: List<Loaded>,
        val route: String?,
        val warnings: List<String>,
    )

    /** The discovery result before [CatalogueSource] instances are wrapped into [Loaded]. */
    private data class SourceLoad(
        val sources: List<CatalogueSource>,
        val route: String?,
        val warnings: List<String>,
    )

    /** Concrete top-level classes of a jar, split by the role they can play during discovery. */
    private data class CandidateClasses(
        val factories: List<String>,
        val sources: List<String>,
    )

    private data class Instantiation(
        val sources: List<CatalogueSource>,
        /** Why this class produced nothing; null when it is simply not a source/factory class. */
        val problem: String?,
    )

    /** Where an entry class was recovered from. Diagnostics only; no behaviour depends on it. */
    private enum class EntryClassOrigin(val label: String) {
        JAR_MANIFEST("jar-manifest"),
        APK_MANIFEST("apk-manifest"),
    }

    private data class IdentityProbe(
        val identity: ExtensionIdentity?,
        val entryClassOrigin: EntryClassOrigin? = null,
    )

    private val classLoaders = mutableListOf<URLClassLoader>()

    /** Loads every extension jar; individual failures are collected, not fatal. */
    fun loadAll(): LoadResult {
        close()
        val loaded = mutableListOf<Loaded>()
        val failures = mutableListOf<String>()
        val jars = mutableListOf<JarState>()
        if (!Files.isDirectory(extensionsDir)) {
            return LoadResult(emptyList(), listOf("extensions dir not found: $extensionsDir"), emptyList(), emptyList())
        }

        for (jar in jarFiles()) {
            val probe = resolveIdentity(jar)
            val identity = probe.identity
            val jarSources = mutableListOf<Loaded>()
            try {
                val outcome = loadJar(jar, identity)
                jarSources += outcome.sources
                loaded += jarSources
                jars += JarState(
                    jar = jar,
                    identity = identity,
                    sources = jarSources.toList(),
                    error = null,
                    loadedVia = outcome.route,
                    entryClassSource = probe.entryClassOrigin?.label,
                    warnings = outcome.warnings,
                )
            } catch (e: Throwable) {
                val root = generateSequence(e) { it.cause }.last()
                val message = "${jar.name}: ${e::class.java.simpleName}: ${e.message}" +
                    " (root: ${root::class.java.simpleName}: ${root.message})"
                failures += message
                jars += JarState(
                    jar = jar,
                    identity = identity,
                    sources = jarSources.toList(),
                    error = message,
                    entryClassSource = probe.entryClassOrigin?.label,
                )
            }
        }

        // Multiple jars can carry the same source (Suwayomi keeps old versions around, and an
        // upgrade may briefly overlap). Keep the highest version per source id; everything else is
        // reported as a duplicate. Version ordering, not file-name lexicographic order, decides.
        val byId = LinkedHashMap<String, Loaded>()
        val duplicates = mutableListOf<String>()
        for (item in loaded) {
            val previous = byId[item.dto.id]
            if (previous == null) {
                byId[item.dto.id] = item
                continue
            }
            val keepNew = item.identity != null && previous.identity != null &&
                ExtensionVersions.isNewer(
                    item.identity!!.versionName,
                    item.identity!!.versionCode,
                    previous.identity!!.versionName,
                    previous.identity!!.versionCode,
                )
            if (keepNew) {
                byId[item.dto.id] = item
                duplicates += "${item.dto.name}: ${item.jar.name} kept, ${previous.jar.name} skipped"
            } else {
                duplicates += "${item.dto.name}: ${previous.jar.name} kept, ${item.jar.name} skipped"
            }
        }
        val warnings = jars.flatMap { state -> state.warnings.map { "${state.jar.name}: $it" } }
        return LoadResult(byId.values.toList(), failures, duplicates, jars, warnings)
    }

    /**
     * Loads [jar] in a throwaway class loader and requires at least one usable source.
     *
     * Used by the installer on the staged `.tmp` file **before** the atomic move, so a jar that
     * links but cannot be instantiated never replaces a working extension.
     */
    fun verify(jar: Path, identity: ExtensionIdentity?): VerifyResult {
        val loader = KomgaDexCompatibility.loader(jar, javaClass.classLoader)
        try {
            val sources = try {
                loadSources(jar, loader, identity).sources
            } catch (e: Throwable) {
                throw asInstallException(jar, e)
            }
            if (sources.isEmpty()) {
                throw ExtensionInstallException(
                    ExtensionInstallCode.CLASS_LOAD_FAILED,
                    "jar 内没有可实例化的 CatalogueSource（混淆或 ABI 不兼容）：${jar.name}",
                )
            }
            return VerifyResult(
                sourceNames = sources.map { it.name },
                sourceIds = sources.map { it.id.toString() },
            )
        } finally {
            runCatching { loader.close() }
        }
    }

    /** Closes every jar class loader; the next [loadAll] re-reads the directory. */
    fun close() {
        classLoaders.forEach { runCatching { it.close() } }
        classLoaders.clear()
    }

    private fun jarFiles(): List<Path> = Files.list(extensionsDir).use { stream ->
        stream.filter { Files.isRegularFile(it) }
            .filter { it.fileName.toString().endsWith(".jar", ignoreCase = true) }
            // T51/H3: no by-name skip. Suwayomi's fake "Local source" `base.jar` contains no
            // CatalogueSource/SourceFactory and is skipped by *content* in loadSources(); a real
            // extension that happens to be called base.jar (this machine: NHentai) is no longer lost.
            .filter { !it.fileName.toString().startsWith(".") }
            .sorted()
            .toList()
    }

    private fun loadJar(jar: Path, identity: ExtensionIdentity?): JarLoad {
        val loader = KomgaDexCompatibility.loader(jar, javaClass.classLoader)
        classLoaders += loader
        val outcome = loadSources(jar, loader, identity)
        if (outcome.sources.isEmpty()) return JarLoad(emptyList(), outcome.route, outcome.warnings)
        val iconUrl = runCatching { iconUrlResolver?.invoke(jar, identity) }.getOrNull()
        return JarLoad(
            sources = outcome.sources.map { Loaded(jar, it, it.toDto(jar, identity, iconUrl), identity) },
            route = outcome.route,
            warnings = outcome.warnings,
        )
    }

    /**
     * T51 discovery priority (see the class doc and `docs/tasks/T51-ext-loader.md` §2):
     *
     *  1. the declared entry class — jar manifest `Tachiyomi-Extension-Class`, else the sibling
     *     APK's `AndroidManifest.xml` (`identity.entryClass`);
     *  2. `SourceFactory` classes (the pre-T22 jars carry the factory but no manifest);
     *  3. concrete `CatalogueSource` classes.
     *
     * Only the first stage that yields sources is instantiated: with a factory present the
     * concrete classes are never constructed, so every source is built once. Problems met earlier
     * are downgraded to warnings when a later stage succeeds, and are reported as the failure only
     * when no stage produced anything. A jar with no candidate class at all is skipped, not failed.
     */
    private fun loadSources(
        jar: Path,
        loader: URLClassLoader,
        identity: ExtensionIdentity?,
    ): SourceLoad {
        val notes = mutableListOf<String>()

        val entryClass = identity?.entryClass
        if (entryClass != null) {
            val entryNotes = mutableListOf<String>()
            val entrySources = instantiateClass(entryClass, loader, entryNotes)
            if (entrySources.isNotEmpty()) {
                return SourceLoad(entrySources, "entry-class:$entryClass", entryNotes)
            }
            notes += entryNotes.map { "entry-class:$entryClass: $it" }
                .ifEmpty { listOf("入口类 $entryClass 没有产出 source") }
        }

        val candidates = candidates(jar, loader, notes)
        if (candidates.factories.isEmpty() && candidates.sources.isEmpty()) {
            if (entryClass != null) {
                // The jar declares an entry class (installer metadata / APK manifest) that could not
                // be loaded, and it offers no other candidate: that is a broken extension, not a
                // "not an extension" jar. Keep it a real failure instead of skipping it silently.
                throw IllegalStateException("${jar.name}: ${notes.joinToString("; ")}")
            }
            // Not an extension jar as far as this host is concerned (e.g. Suwayomi's fake
            // "Local source" base.jar). Skipping it must not be a load failure.
            notes += "jar 内没有 CatalogueSource/SourceFactory，按非扩展 jar 跳过"
            return SourceLoad(emptyList(), "skipped:no-catalogue-source", notes)
        }

        if (candidates.factories.isNotEmpty()) {
            val factorySources = mutableListOf<CatalogueSource>()
            for (factoryClass in candidates.factories) {
                factorySources += instantiateClass(factoryClass, loader, notes)
            }
            if (factorySources.isNotEmpty()) {
                if (candidates.sources.isNotEmpty()) {
                    notes += "工厂已产出 ${factorySources.size} 个源；未再实例化 ${candidates.sources.size} 个具体类" +
                        "（与上游入口类语义一致，避免同一源被构造两次）"
                }
                return SourceLoad(factorySources, "factory:${candidates.factories.joinToString(",")}", notes)
            }
        }

        val scanned = mutableListOf<CatalogueSource>()
        for (sourceClass in candidates.sources) {
            scanned += instantiateClass(sourceClass, loader, notes)
        }
        if (scanned.isNotEmpty()) return SourceLoad(scanned, "scan", notes)

        val detail = notes.take(3).joinToString("; ").ifBlank { "没有找到 CatalogueSource 实现" }
        throw IllegalStateException("${jar.name}: $detail")
    }

    /** Loads every top-level class of [jar] once and sorts it by the discovery role it can play. */
    private fun candidates(
        jar: Path,
        loader: URLClassLoader,
        notes: MutableList<String>,
    ): CandidateClasses {
        val factories = mutableListOf<String>()
        val sources = mutableListOf<String>()
        val classNames = JarFile(jar.toFile()).use { jarFile ->
            jarFile.entries().asSequence()
                .map { it.name }
                .filter { it.endsWith(".class") && !it.contains('$') }
                .map { it.removeSuffix(".class").replace('/', '.') }
                .toList()
        }
        for (className in classNames) {
            val clazz = try {
                Class.forName(className, false, loader)
            } catch (e: Throwable) {
                notes += "类 $className 无法链接：${describe(e)}"
                continue
            }
            if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers)) continue
            if (CatalogueSource::class.java.isAssignableFrom(clazz)) sources += className
            if (SourceFactory::class.java.isAssignableFrom(clazz)) factories += className
        }
        return CandidateClasses(factories, sources)
    }

    private fun instantiateClass(
        className: String,
        loader: ClassLoader,
        notes: MutableList<String>,
    ): List<CatalogueSource> {
        val clazz = try {
            Class.forName(className, false, loader)
        } catch (e: Throwable) {
            notes += "类 $className 无法加载：${describe(e)}"
            return emptyList()
        }
        val outcome = instantiate(clazz)
        outcome.problem?.let { notes += it }
        return outcome.sources
    }

    /**
     * Instantiates one class strictly once, as either a `CatalogueSource` or a `SourceFactory`.
     * The [Instantiation.problem] is a *candidate* reason, not a failure: the caller decides
     * whether it becomes a real error or a debug note.
     */
    private fun instantiate(clazz: Class<*>): Instantiation {
        if (clazz.isInterface || Modifier.isAbstract(clazz.modifiers)) return Instantiation(emptyList(), null)
        if (CatalogueSource::class.java.isAssignableFrom(clazz)) {
            return try {
                val instance = clazz.getDeclaredConstructor().also { it.isAccessible = true }.newInstance()
                Instantiation(listOf(instance as CatalogueSource), null)
            } catch (e: Throwable) {
                Instantiation(emptyList(), "cannot instantiate ${clazz.name}: ${describe(e)}")
            }
        }
        if (SourceFactory::class.java.isAssignableFrom(clazz)) {
            return try {
                val factory = clazz.getDeclaredConstructor().also { it.isAccessible = true }.newInstance()
                    as SourceFactory
                val created = factory.createSources().filterIsInstance<CatalogueSource>()
                if (created.isEmpty()) {
                    Instantiation(emptyList(), "${clazz.name}: createSources() 没有返回 CatalogueSource")
                } else {
                    Instantiation(created, null)
                }
            } catch (e: Throwable) {
                Instantiation(emptyList(), "cannot instantiate factory ${clazz.name}: ${describe(e)}")
            }
        }
        return Instantiation(emptyList(), null)
    }

    private fun asInstallException(jar: Path, error: Throwable): ExtensionInstallException {
        val root = generateSequence(error) { it.cause }.last()
        return ExtensionInstallException(
            ExtensionInstallCode.CLASS_LOAD_FAILED,
            "扩展无法实例化：${jar.name}：${error::class.java.simpleName}: ${error.message}" +
                " (root: ${root::class.java.simpleName}: ${root.message})",
            error,
        )
    }

    private fun describe(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return buildString {
            append(error::class.java.simpleName)
            error.message?.let { append(": ").append(it) }
            if (root !== error) {
                append(" (root: ").append(root::class.java.simpleName)
                root.message?.let { append(": ").append(it) }
                append(')')
            }
        }
    }

    /**
     * Identity from the installer-written manifest attributes, else from the file name.
     * T51/H5: a pre-T22 jar (no `Tachiyomi-Extension-*` attributes) additionally borrows the entry
     * class from a sibling `.apk` with the same stem, because the APK → jar conversion dropped it.
     */
    fun identityOf(jar: Path): ExtensionIdentity? = resolveIdentity(jar).identity

    private fun resolveIdentity(jar: Path): IdentityProbe {
        val manifest = ExtensionJars.readManifestAttributes(jar)
        val fromJarManifest = ExtensionIdentity.fromJarManifest(manifest, jar)
        val fromApk = runCatching { readSiblingApkIdentity(jar) }.getOrNull()

        if (fromJarManifest != null) {
            // The installer-written attributes are authoritative for package/version/entry class.
            if (fromJarManifest.entryClass != null) {
                return IdentityProbe(fromJarManifest, EntryClassOrigin.JAR_MANIFEST)
            }
            // A jar installed from a plain .jar may carry no entry class; the sibling APK can still
            // name it, provided the class really is inside this jar.
            val apkEntry = fromApk?.entryClass?.takeIf { ExtensionJars.hasClassEntry(jar, it) }
                ?: return IdentityProbe(fromJarManifest)
            return IdentityProbe(
                fromJarManifest.copy(entryClass = apkEntry),
                EntryClassOrigin.APK_MANIFEST,
            )
        }

        // Pre-T22 jar: the APK of the same stem (Suwayomi wrote both) is the only trustworthy
        // source of the entry class. Require the class to exist in the jar so a stray or renamed
        // APK cannot redirect this jar to another extension's entry point.
        val apkEntry = fromApk?.entryClass?.takeIf { ExtensionJars.hasClassEntry(jar, it) }
        if (fromApk != null && apkEntry != null) {
            return IdentityProbe(fromApk.copy(entryClass = apkEntry), EntryClassOrigin.APK_MANIFEST)
        }
        return IdentityProbe(ExtensionIdentity.fromFileName(jar))
    }

    /** Reads `AndroidManifest.xml` of `<stem>.apk` next to [jar] (same stem, `.apk` suffix). */
    private fun readSiblingApkIdentity(jar: Path): ExtensionIdentity? {
        val name = jar.fileName.toString()
        if (!name.endsWith(".jar", ignoreCase = true)) return null
        val apk = jar.resolveSibling(name.dropLast(".jar".length) + ".apk")
        if (!Files.isRegularFile(apk)) return null
        val manifest = ZipFile(apk.toFile()).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return null
            AndroidManifestParser.parse(zip.getInputStream(entry).readBytes())
        }
        return ExtensionIdentity.fromApk(manifest)
    }

    private fun CatalogueSource.toDto(
        jar: Path,
        identity: ExtensionIdentity?,
        iconUrl: String? = null,
    ): SourceDto {
        val standardPackage = identity?.packageName?.startsWith(ExtensionIdentity.PREFIX) == true
        val filePrefix = jar.nameWithoutExtension.substringBeforeLast('-', jar.nameWithoutExtension)
        val extensionName = if (identity != null && standardPackage) {
            "tachiyomi-${identity.tachiyomiId}"
        } else {
            filePrefix
        }
        return SourceDto(
            id = id.toString(),
            name = name,
            displayName = name,
            lang = lang,
            supportsLatest = supportsLatest,
            contentWarning = "",
            isConfigurable = this is ConfigurableSource,
            iconUrl = iconUrl,
            extensionName = extensionName,
            extensionPackage = identity?.packageName ?: extensionName,
            extensionVersion = identity?.versionName,
        )
    }

    companion object {
        /**
         * Extension jars are named either `tachiyomi-<lang>.<pkg>-<version>.jar` (Suwayomi's
         * convention) or `base(<n>)-<version>.jar` for the pre-installed ones.
         *
         * Kept for callers that only have a file name (reports); the loader itself prefers the
         * jar manifest written by the installer.
         */
        fun parseExtensionIdentity(jar: Path): Pair<String?, String?> {
            val name = jar.nameWithoutExtension
            val dash = name.lastIndexOf('-')
            return if (dash > 0) {
                name.substring(0, dash) to name.substring(dash + 1)
            } else {
                name to null
            }
        }

        fun defaultExtensionsDir(): Path = app.shiori.sourcehost.api.HostPaths.defaultExtensionsDir()
    }
}

/** Small helper used by discovery to keep the jar file list stable. */
internal fun File.extensionJar(): Boolean = extension.equals("jar", ignoreCase = true)
