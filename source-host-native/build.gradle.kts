// Shiori :source-host-native — the lightweight extension host.
//
// It boots only Suwayomi's AndroidCompat (Koin + fake filesystem + a real emulated
// android.content.Context), loads extension jars itself, and calls CatalogueSource directly.
// It never starts suwayomi.tachidesk.MainKt: no HTTP server, no 4567, no database, no updater.
//
// Classpath contract (see NATIVE_HOST.md):
//   1. this module + :source-api + :core-common + their JVM dependencies FIRST
//   2. suwayomi.jar LAST (only for androidcompat / android.* / koin / typesafe-config)
// That ordering keeps `eu.kanade.tachiyomi.source.*` resolving to Shiori's JVM ABI while
// android.* comes from AndroidCompat. suwayomi.jar is a `runtimeOnly` file dependency, not a
// compile dependency: no Suwayomi business class is referenced from source code.
import java.io.File

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

dependencies {
    api(projects.sourceHostApi)
    // T6R: wire protocol + framing shared with the UI-side RemoteSourceHost. This module hosts
    // the daemon; :desktop never sees it.
    implementation(projects.sourceHostIpc)
    implementation(projects.sourceApi)
    implementation(projects.coreCommon)

    implementation(libs.bundles.coroutines)
    implementation(libs.bundles.serialization)
    implementation(libs.okhttp)
    implementation(libs.asm.tree)

    // android.* signatures only; runtime implementations come from suwayomi.jar.
    compileOnly(projects.androidCompileStubs)

    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)
    // T23: extension-preference mapping tests use the *compile-only* Android signatures as a
    // stand-in runtime (a fake Context/SharedPreferences), so they need no AndroidCompat.
    testImplementation(projects.androidCompileStubs)

    // suwayomi.jar is appended to the JavaExec classpath explicitly (see nativeSmoke) so it
    // always comes AFTER :source-api/:core-common. Putting it in `runtimeOnly` made Gradle
    // order it first, which made extensions link against Suwayomi's old source-api.
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

fun suwayomiJarCandidates(): List<String> {
    val property = project.findProperty("shioriSuwayomiJar")?.toString()
    val env = System.getenv("SHIORI_SUWAYOMI_JAR")
    return listOfNotNull(
        property?.takeIf { it.isNotBlank() },
        env?.takeIf { it.isNotBlank() },
        rootProject.file("../_spike/suwayomi/suwayomi.jar").absolutePath,
        rootProject.file("../_archive/_spike/suwayomi/suwayomi.jar").absolutePath,
        rootProject.file("vendor/suwayomi/suwayomi.jar").absolutePath,
    )
}

fun resolveSuwayomiJar(): String =
    suwayomiJarCandidates().firstOrNull { File(it).isFile } ?: suwayomiJarCandidates().first()

// Native host acceptance: run the lightweight host in its own JVM (no Suwayomi server).
// Usage: ./gradlew :source-host-native:nativeSmoke [-PnativeExtDir=<dir>] [-PnativeQuery=<q>]
tasks.register<JavaExec>("nativeSmoke") {
    group = "verification"
    description = "Lightweight extension host acceptance: list/search/details/chapters/pages/image"
    mainClass.set("app.shiori.sourcehost.native.NativeHostSmokeKt")
    // Order matters: Shiori's source-api/core-common must precede suwayomi.jar so that
    // `eu.kanade.tachiyomi.*` resolves to the JVM ABI, while android.* still comes from
    // AndroidCompat. Appending the jar last makes that deterministic.
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty(
        "shiori.native.extDir",
        project.findProperty("nativeExtDir")?.toString()
            ?: System.getenv("SHIORI_EXTENSIONS_DIR")
            ?: "",
    )
    systemProperty(
        "shiori.native.query",
        project.findProperty("nativeQuery")?.toString() ?: "海贼王",
    )
    systemProperty(
        "shiori.native.report",
        rootProject.file("docs/evidence/native-host-smoke-report.txt").absolutePath,
    )
    if (project.hasProperty("nativeVerboseClass")) {
        jvmArgs("-verbose:class")
    }
}

// T6R diagnostic: print the AndroidCompat/AppDirs locations after redirecting the root dir.
// Usage: ./gradlew :source-host-native:hostPathsProbe -PhostDataDir=<dir>
tasks.register<JavaExec>("hostPathsProbe") {
    group = "verification"
    description = "Verify AndroidCompat data dirs can be redirected into a caller-supplied root"
    mainClass.set("app.shiori.sourcehost.native.HostPathsProbeKt")
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    val dir = project.findProperty("hostDataDir")?.toString() ?: ""
    args = listOf(dir)
}

// T6R/T7: build the standalone host runtime that `RemoteSourceHost` launches.
//
//   build/host-dist/
//     lib/*.jar            (this module's runtime classpath, Shiori ABI first)
//     lib/suwayomi.jar     (AndroidCompat only; always LAST in classpath.txt)
//     classpath.txt        (one jar per line, relative to this directory, order is the contract)
//
// The explicit classpath file preserves the T2R ordering rule; a `lib/*` wildcard would not.
tasks.register("hostDist") {
    group = "distribution"
    description = "Assemble the out-of-process extension host runtime (libs + ordered classpath.txt)"
    val runtimeClasspath = configurations["runtimeClasspath"]
    val hostJar = tasks.named<Jar>("jar")
    inputs.files(runtimeClasspath)
    inputs.file(hostJar.flatMap { it.archiveFile })
    // suwayomi.jar is a 174 MB third-party runtime and is not in this repository, so it cannot be
    // a mandatory input: declaring it unconditionally failed `./gradlew build` on any clean clone.
    // Without it the host cannot be assembled, so the task is skipped and says why.
    val suwayomiJar = resolveSuwayomiJar()
    if (File(suwayomiJar).isFile) {
        inputs.file(suwayomiJar)
    }
    outputs.dir(layout.buildDirectory.dir("host-dist"))
    onlyIf {
        val jar = File(resolveSuwayomiJar())
        if (!jar.isFile) {
            logger.lifecycle(
                "hostDist SKIPPED: suwayomi.jar not found. Tried:\n" +
                    suwayomiJarCandidates().joinToString("\n") { "  - $it" } +
                    "\nPass -PshioriSuwayomiJar=<path> or set SHIORI_SUWAYOMI_JAR.",
            )
        }
        jar.isFile
    }

    doLast {
        val distDir = layout.buildDirectory.dir("host-dist").get().asFile
        delete(distDir)
        val lib = File(distDir, "lib").apply { mkdirs() }

        val used = mutableSetOf<String>()
        fun copyInto(file: File): String {
            var name = file.name
            var index = 1
            while (!used.add(name)) {
                name = "${file.nameWithoutExtension}-$index.${file.extension}"
                index++
            }
            file.copyTo(File(lib, name), overwrite = true)
            return "lib/$name"
        }

        val classpathEntries = mutableListOf<String>()
        // The host's own jar must be present: `runtimeClasspath` of a module contains its classes
        // directory, not its jar, and only jars are copied.
        classpathEntries += copyInto(hostJar.get().archiveFile.get().asFile)
        runtimeClasspath.files
            .filter { it.isFile && it.extension.equals("jar", ignoreCase = true) }
            .sortedBy { it.name }
            .forEach { classpathEntries += copyInto(it) }

        val suwayomi = File(resolveSuwayomiJar())
        if (!suwayomi.isFile) {
            throw GradleException(
                "suwayomi.jar not found: ${suwayomi.absolutePath}. " +
                    "Pass -PshioriSuwayomiJar=<path> or set SHIORI_SUWAYOMI_JAR.",
            )
        }
        // Must stay last: Shiori's :source-api wins the `eu.kanade.tachiyomi.*` packages.
        classpathEntries += copyInto(suwayomi)

        File(distDir, "classpath.txt").writeText(classpathEntries.joinToString("\n") + "\n")
        // T22: APK -> jar conversion shells out to dex-tools. Ship the proven toolchain next to
        // the host jars so the runtime is self-contained (the host looks for `<dist>/dex-tools`).
        //
        // Path resolution: explicit Gradle property first, then the known workspace locations in
        // order. A single hard-coded path breaks whenever the tree is tidied up (the probe tree
        // may live under `_archive/`), so keep the candidates list instead.
        val dexTools = listOfNotNull(
            providers.gradleProperty("shioriDexTools").orNull?.let { file(it) },
            rootProject.file("../_spike/dex-tools-v2.4"),
            rootProject.file("../_archive/_spike/dex-tools-v2.4"),
            rootProject.file("vendor/dex-tools-v2.4"),
        ).firstOrNull { it.isDirectory }
        if (dexTools != null) {
            project.copy {
                from(dexTools)
                into(File(distDir, "dex-tools"))
            }
            println("host-dist-dex-tools=${File(distDir, "dex-tools").absolutePath} (source=${dexTools.absolutePath})")
        } else {
            println("host-dist-dex-tools=MISSING; APK install will report DEX_TOOLS_MISSING")
        }
        println("host-dist=${distDir.absolutePath}")
        println("host-dist-jars=${classpathEntries.size}")
        println("host-dist-bytes=${distDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }}")
    }
}

// T6R acceptance: host data-dir redirect (platform Tachidesk dir must stay untouched).
tasks.register<JavaExec>("hostDataDirCheck") {
    group = "verification"
    description = "Start the host with a custom data dir and prove AppDirs/Tachidesk is untouched"
    mainClass.set("app.shiori.sourcehost.native.HostDataDirCheckKt")
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty("shiori.hostDist", layout.buildDirectory.dir("host-dist").get().asFile.absolutePath)
    systemProperty(
        "shiori.hostDataDirCheck.report",
        rootProject.file("docs/evidence/t6r/host-data-dir-report.txt").absolutePath,
    )
}

// T22 acceptance: whole extension install chain (APK -> dex2jar -> atomic jar -> hot reload,
// duplicate/downgrade/upgrade, corrupt/manifest/class-load failures, uninstall) in one host JVM.
// Usage: ./gradlew :source-host-native:extensionInstallAcceptance
tasks.register<JavaExec>("extensionInstallAcceptance") {
    group = "verification"
    description = "T22: install real .apk/.jar extensions, upgrade, reject conflicts, fail cleanly, uninstall"
    mainClass.set("app.shiori.sourcehost.native.ExtensionInstallAcceptanceKt")
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty(
        "shiori.t22.report",
        rootProject.file("docs/evidence/t22/extension-install-report.txt").absolutePath,
    )
    project.findProperty("t22Apk")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.t22.apk", it)
    }
    project.findProperty("t22Jar")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.t22.jar", it)
    }
    project.findProperty("t22Obfuscated")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.t22.obfuscated", it)
    }
    outputs.upToDateWhen { false }
}

// T23 acceptance: extension PreferenceScreen -> DTO + read/write against real extensions.
// Two JVM runs on one data dir: `write` changes an observable setting, `verify` (new JVM)
// proves the value survived a host restart. Aggregated by `extensionPreferencesAcceptance`.
val t23DataDir = rootProject.file("build/t23-prefs-data")
val t23ReportDir = rootProject.file("docs/evidence/t23")

fun registerT23Phase(taskName: String, phase: String): TaskProvider<JavaExec> =
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "T23 extension settings: $phase phase (real extensions, real SharedPreferences)"
        mainClass.set("app.shiori.sourcehost.native.ExtensionPreferencesAcceptanceKt")
        classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
        workingDir = rootProject.projectDir
        jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
        systemProperty("shiori.t23.phase", phase)
        systemProperty("shiori.t23.dataDir", t23DataDir.absolutePath)
        systemProperty("shiori.t23.report", File(t23ReportDir, "extension-prefs-$phase-report.txt").absolutePath)
        project.findProperty("t23ExtDir")?.toString()?.takeIf { it.isNotBlank() }?.let {
            systemProperty("shiori.t23.extDir", it)
        }
        outputs.upToDateWhen { false }
    }

val t23Write = registerT23Phase("extensionPreferencesAcceptanceWrite", "write")
val t23Verify = registerT23Phase("extensionPreferencesAcceptanceVerify", "verify")
t23Verify.configure { dependsOn(t23Write) }
tasks.register("extensionPreferencesAcceptance") {
    group = "verification"
    description = "T23: list real extension settings, change one, prove behaviour change + restart persistence"
    dependsOn(t23Verify)
}

// T29 acceptance: extension icon extraction/caching (real APKs + real jars, two JVM phases).
// Usage: ./gradlew :source-host-native:extensionIconAcceptance
val t29DataDir = rootProject.file("build/t29-icon-data")
val t29ExtDir = rootProject.file("build/t29-icon-ext")
val t29ReportDir = rootProject.file("docs/evidence/t29")

fun registerT29Phase(taskName: String, phase: String): TaskProvider<JavaExec> =
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "T29 extension icons: $phase phase (extraction, caching, upgrade refresh)"
        mainClass.set("app.shiori.sourcehost.native.ExtensionIconAcceptanceKt")
        classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
        workingDir = rootProject.projectDir
        jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
        systemProperty("shiori.t29.phase", phase)
        systemProperty("shiori.t29.dataDir", t29DataDir.absolutePath)
        systemProperty("shiori.t29.extDir", t29ExtDir.absolutePath)
        systemProperty("shiori.t29.report", File(t29ReportDir, "extension-icon-$phase-report.txt").absolutePath)
        outputs.upToDateWhen { false }
    }

val t29First = registerT29Phase("extensionIconAcceptanceFirst", "first")
val t29Verify = registerT29Phase("extensionIconAcceptanceVerify", "verify")
t29Verify.configure { dependsOn(t29First) }
tasks.register("extensionIconAcceptance") {
    group = "verification"
    description = "T29: extract real extension icons, prove fallbacks, cache reuse and upgrade refresh"
    dependsOn(t29Verify)
}

// Prints the exact runtime classpath (host classes first, suwayomi.jar last) for external
// verification: crash-isolation experiments and `java -verbose:class` dependency analysis.
tasks.register("printNativeClasspath") {
    group = "verification"
    doLast {
        val cp = sourceSets["main"].runtimeClasspath.files.filterNot { it.name == "suwayomi.jar" }
            .map { it.absolutePath } + resolveSuwayomiJar()
        println(cp.joinToString(File.pathSeparator))
    }
}

// Prints the filter tree of loaded sources (real extensions, no mocks).
// Usage: ./gradlew :source-host-native:nativeFilterProbe [-PnativeFilterSource=<name>]
tasks.register<JavaExec>("nativeFilterProbe") {
    group = "verification"
    description = "Print the filter tree exposed by loaded extension sources"
    mainClass.set("app.shiori.sourcehost.native.NativeFilterProbeKt")
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty(
        "shiori.native.extDir",
        project.findProperty("nativeExtDir")?.toString()
            ?: System.getenv("SHIORI_EXTENSIONS_DIR")
            ?: "",
    )
    systemProperty(
        "shiori.native.filterSource",
        project.findProperty("nativeFilterSource")?.toString() ?: "",
    )
}

// Filter forwarding acceptance against a real extension source (tree -> semantic filters ->
// malformed payload degradation).
// Usage: ./gradlew :source-host-native:nativeFilterSmoke [-PnativeFilterQuery=<keyword>]
tasks.register<JavaExec>("nativeFilterSmoke") {
    group = "verification"
    description = "Filter tree + filtered search acceptance against a real installed source"
    mainClass.set("app.shiori.sourcehost.native.NativeFilterSmokeKt")
    classpath = sourceSets["main"].runtimeClasspath + files(resolveSuwayomiJar())
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty(
        "shiori.native.extDir",
        project.findProperty("nativeExtDir")?.toString()
            ?: System.getenv("SHIORI_EXTENSIONS_DIR")
            ?: "",
    )
    systemProperty(
        "shiori.native.filterQuery",
        project.findProperty("nativeFilterQuery")?.toString() ?: "海贼王",
    )
    systemProperty(
        "shiori.native.filterReport",
        rootProject.file("docs/evidence/native-filter-report.txt").absolutePath,
    )
}
