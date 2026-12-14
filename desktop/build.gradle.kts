import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

/** Output of `:source-host-native:hostDist` — the runtime the UI launches as a child JVM. */
val hostDistDir = rootProject.layout.projectDirectory.dir("source-host-native/build/host-dist").asFile

dependencies {
    implementation(projects.uiKomikku)
    // T4: Shiori-owned UI layer (DTOs, screens, composition locals). No android.* anywhere.
    implementation(projects.uiShiori)
    // T43: the engine's object graph. :desktop now only builds a window over it (Main.kt); the
    // SQLDelight stores / download engine / backup / extension manager live in :engine-core.
    implementation(projects.engineCore)
    // T6R: the UI talks to an *out-of-process* extension host through :source-host-ipc only.
    // It must never depend on :source-host-native (:source-api / androidcompat / suwayomi.jar).
    implementation(projects.sourceHostIpc)
    // T5/T6: the shelf and reading progress persist through Komikku's own repositories (T3).
    // The graph itself lives in :engine-core; these stay for the e2e runs/tests in this module
    // that build a small graph of their own (RealChainE2E, the Compose UI e2e tests).
    implementation(projects.data)
    implementation(projects.domain)
    implementation(projects.coreCommon)
    implementation(libs.injekt)
    // T5: explicit Coil 3 JVM ImageLoader (memory + disk cache) for reader pages.
    implementation(libs.coil.core)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okio)
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    // T43: the deterministic SourceHostApi fake moved to :engine-core's test fixtures.
    testImplementation(testFixtures(projects.engineCore))
    // T5 acceptance: reader progress must survive a process restart through the real database.
    testImplementation(projects.data)
    testImplementation(projects.domain)
    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)

    // T6 end-to-end UI test: Compose Multiplatform's desktop harness is JUnit4-based.
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(compose.desktop.currentOs)
    testImplementation(libs.junit4)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
    systemProperty("shiori.evidenceDir", rootProject.file("docs/evidence").absolutePath)
    // T6R host lifecycle tests read this; only :desktop:hostTest actually needs the runtime.
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
}

/**
 * Only `HostProcessTest` launches the out-of-process host, and that runtime needs the 174 MB
 * `suwayomi.jar`, which is a third-party binary and therefore not in this repository. Hanging
 * that dependency on every Test task made `./gradlew build` fail on a clean clone, so the host
 * test gets its own opt-in task and `test` skips the single class that needs it.
 *
 *   ./gradlew build                             # no external binary needed
 *   ./gradlew :desktop:hostTest -PshioriSuwayomiJar=<path>
 */
tasks.named<Test>("test") {
    filter {
        excludeTestsMatching("app.shiori.desktop.e2e.HostProcessTest")
    }
}

tasks.register<Test>("hostTest") {
    group = "verification"
    description = "T6R: real out-of-process host lifecycle (needs suwayomi.jar, see README)"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("app.shiori.desktop.e2e.HostProcessTest")
    }
    systemProperty("java.awt.headless", "true")
    systemProperty("shiori.evidenceDir", rootProject.file("docs/evidence").absolutePath)
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    dependsOn(":source-host-native:hostDist")
    doFirst {
        if (!rootProject.file("source-host-native/build/host-dist/classpath.txt").isFile) {
            throw GradleException(
                "hostTest needs the extension host runtime (source-host-native/build/host-dist), " +
                    "which is assembled from suwayomi.jar. Point -PshioriSuwayomiJar=<path> or " +
                    "SHIORI_SUWAYOMI_JAR at that jar (about 174 MB, not in this repository) and retry.",
            )
        }
    }
}

/**
 * T6 end-to-end UI test, run with JUnit4 (the Compose harness does not speak the JUnit Platform).
 * Kept as its own task so the JUnit5 tests above and this one never fight over the runner:
 *
 *   ./gradlew :desktop:uiE2eTest
 *
 * It drives the real screens against the real SQLDelight database and a fake `SourceHostApi`
 * (deterministic, no network), covering: browse -> source -> search -> detail -> reader ->
 * add to library -> restart -> shelf and reading position still there.
 */
tasks.register<Test>("uiE2eTest") {
    group = "verification"
    description = "T6 offline end-to-end UI test (real database + fake host, JUnit4 Compose harness)"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnit()
    filter {
        includeTestsMatching("app.shiori.desktop.e2e.*")
    }
    systemProperty("java.awt.headless", "true")
    systemProperty("shiori.evidenceDir", rootProject.file("docs/evidence").absolutePath)
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
}

compose.desktop {
    application {
        mainClass = "app.shiori.desktop.MainKt"

        nativeDistributions {
            // Executable / installer name — always "Shiori", never Komikku/Tachiyomi.
            packageName = "Shiori"
            // Dmg requires MAJOR > 0, so the single source of truth stays 1.0.0 across targets.
            packageVersion = "1.0.0"
            description = "Shiori — desktop manga reader (Komikku-based)"
            vendor = "Shiori"
            copyright = "© 2026 Shiori"
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb)

            // T7: jpackage's jdeps pass under-detects the modules a Java/Compose app needs at
            // runtime. Without these the packaged app fails with `NoClassDefFoundError:
            // java/sql/DriverManager` (SQLDelight/JDBC) or breaks TLS/host startup.
            //   java.sql            — SQLDelight + sqlite-jdbc
            //   java.naming         — JDBC/OkHttp service lookups
            //   java.management     — JVM inspection used by libs
            //   java.logging        — slf4j/jul bridges
            //   java.xml            — jsoup / extension parsers
            //   java.security.jgss  — Kerberos/SPNEGO paths in OkHttp
            //   jdk.crypto.ec       — TLS ECDHE (HTTPS to sources)
            //   jdk.unsupported     — sun.misc.Unsafe used by Netty/Sqlite/JNA paths
            //   jdk.zipfs           — jar/zip file systems (extensions)
            modules(
                "java.sql",
                "java.naming",
                "java.management",
                "java.logging",
                "java.xml",
                "java.security.jgss",
                "jdk.crypto.ec",
                "jdk.unsupported",
                "jdk.zipfs",
            )

            windows {
                menuGroup = "Shiori"
                shortcut = true
                dirChooser = true
                upgradeUuid = "5c9f2b6e-3f0a-4a9b-9d1e-7c1a2f0b8d34"
            }
        }
    }
}

tasks.withType<JavaExec>().configureEach {
    if (project.hasProperty("shioriSmokeTest")) {
        systemProperty("shiori.smokeTest", "true")
    }
    if (project.hasProperty("shioriSmokeReport")) {
        systemProperty("shiori.smokeReport", project.property("shioriSmokeReport").toString())
    }
    if (project.hasProperty("shioriDataDir")) {
        systemProperty("shiori.dataDir", project.property("shioriDataDir").toString())
    }
    if (project.hasProperty("shioriExtensionsDir")) {
        systemProperty("shiori.extensionsDir", project.property("shioriExtensionsDir").toString())
    }
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

/**
 * `run` no longer gets suwayomi.jar: the UI process must stay free of Android/Suwayomi classes
 * (that is the T6R point). It only needs to know where the child host runtime lives.
 */
afterEvaluate {
    tasks.named<JavaExec>("run") {
        dependsOn(":source-host-native:hostDist")
        systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    }
}

/**
 * T31 — font rendering probe (source: `desktop/src/test/kotlin/app/shiori/desktop/fontprobe/`).
 *
 *   ./gradlew :desktop:fontProbe -PprobeMode=metrics \
 *       -PprobeOut=docs/evidence/t31/metrics.png [-PprobeDensity=1.5] [-PprobeRenderApi=SOFTWARE]
 *
 * Opens a fixed-size undecorated window, renders the fixed bilingual sample, screenshots that
 * window from inside the same process (AWT `Robot`) and exits. Passed through:
 * `probeMode` (render|metrics|family), `probeDensity`, `probeOut`, `probeWidth`, `probeHeight`,
 * `probeRenderApi` (skiko backend; omitted = Direct3D default).
 *
 * `-Dsun.java2d.uiScale=1` keeps AWT in device pixels, so the window is exactly `probeWidth` ×
 * `probeHeight` pixels and the screenshot rectangle is exact; the dp→px factor under test is
 * provided by Compose's `LocalDensity` instead of by the OS scale.
 */
tasks.register<JavaExec>("fontProbe") {
    group = "verification"
    description = "T31: render the fixed font-probe sample in a real window and screenshot it"
    mainClass.set("app.shiori.desktop.fontprobe.FontProbeMainKt")
    classpath = sourceSets["test"].runtimeClasspath
    workingDir = rootProject.projectDir
    dependsOn("testClasses")
    systemProperty("java.awt.headless", "false")
    jvmArgs("-Dsun.java2d.uiScale=1", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8")
    mapOf(
        "probeMode" to "mode",
        "probeDensity" to "density",
        "probeOut" to "out",
        "probeWidth" to "width",
        "probeHeight" to "height",
    ).forEach { (gradleKey, propertyKey) ->
        project.findProperty(gradleKey)?.toString()?.takeIf { it.isNotBlank() }?.let {
            systemProperty("shiori.fontprobe.$propertyKey", it)
        }
    }
    project.findProperty("probeRenderApi")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("skiko.renderApi", it)
    }
    outputs.upToDateWhen { false }
}

/**
 * T6 real-chain acceptance (network, real extension jars, real database):
 *
 *   ./gradlew :desktop:runE2E [-PshioriSearch=<query>] [-PshioriSource=<source id>]
 *
 * Uses the same RemoteSourceHost as the app, lists sources, searches, opens details + chapters,
 * fetches one page image, writes manga/chapters/progress/library into the real SQLDelight database,
 * then reopens the database and verifies the shelf and reading position survive. Writes
 * docs/evidence/t6/e2e-real-report.txt and exits non-zero on failure.
 */
tasks.register<JavaExec>("runE2E") {
    group = "verification"
    description = "T6 real-chain E2E over the out-of-process host: search -> pages -> progress -> restart"
    mainClass.set("app.shiori.desktop.e2e.RealChainE2EKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    dependsOn(":source-host-native:hostDist")
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    systemProperty(
        "shiori.e2e.report",
        rootProject.file("docs/evidence/t6/e2e-real-report.txt").absolutePath,
    )
    systemProperty("shiori.e2e.dataDir", rootProject.file("build/e2e-data").absolutePath)
    project.findProperty("shioriSearch")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.e2e.query", it)
    }
    project.findProperty("shioriSource")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.e2e.sourceId", it)
    }
    project.findProperty("shioriExtensionsDir")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.extensionsDir", it)
    }
}

/**
 * T22 acceptance over the real process boundary: pick a real `.apk`, install it through
 * `RemoteSourceHost` (out-of-process host), see the new source on the same host PID, reject a
 * duplicate, uninstall it again — with the UI process proving it cannot load extension classes.
 *
 *   ./gradlew :desktop:extensionInstallE2E [-Pt22Apk=<path>]
 */
tasks.register<JavaExec>("extensionInstallE2E") {
    group = "verification"
    description = "T22: APK install/duplicate/uninstall through the out-of-process host (same host PID)"
    mainClass.set("app.shiori.desktop.e2e.ExtensionInstallE2EKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    dependsOn(":source-host-native:hostDist")
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    systemProperty(
        "shiori.t22e2e.report",
        rootProject.file("docs/evidence/t22/extension-install-e2e-report.txt").absolutePath,
    )
    systemProperty("shiori.t22e2e.dataDir", rootProject.file("build/t22-e2e-data").absolutePath)
    project.findProperty("t22Apk")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.t22.apk", it)
    }
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    outputs.upToDateWhen { false }
}

/**
 * T23 acceptance over the real process boundary: read an installed extension's settings through
 * IPC, change one value, see it in the refreshed snapshot and in a fresh read, same host PID.
 *
 *   ./gradlew :desktop:extensionPreferencesE2E [-Pt23ExtDir=<dir>]
 */
tasks.register<JavaExec>("extensionPreferencesE2E") {
    group = "verification"
    description = "T23: extension settings read/write through the out-of-process host (same host PID)"
    mainClass.set("app.shiori.desktop.e2e.ExtensionPreferencesE2EKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    dependsOn(":source-host-native:hostDist")
    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    systemProperty(
        "shiori.t23e2e.report",
        rootProject.file("docs/evidence/t23/extension-prefs-e2e-report.txt").absolutePath,
    )
    systemProperty("shiori.t23e2e.dataDir", rootProject.file("build/t23-e2e-data").absolutePath)
    project.findProperty("t23ExtDir")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.t23.extDir", it)
    }
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    outputs.upToDateWhen { false }
}

/**
 * T6R acceptance evidence: prove the UI process never loads Android/Suwayomi/extension classes.
 *
 * Runs the real composition root (which launches the child host, lists sources, kills it, restarts
 * it) with `-Xlog:class+load` on the UI JVM, and with the child host's own class log enabled.
 * After the JVM exits the task parses both logs:
 *
 *  - UI log must contain **zero** `android.*`, `xyz.nulldev.androidcompat.*`,
 *    `xyz.nulldev.ts.config.*`, `eu.kanade.tachiyomi.extension.*`, `suwayomi.tachidesk.*`
 *    and no class sourced from suwayomi.jar;
 *  - host log must contain those packages (positive control), otherwise the check is meaningless.
 */
val hostIsolationCheck = tasks.register<JavaExec>("hostIsolationCheck") {
    group = "verification"
    description = "T6R: prove UI-process isolation and host restart (class-load evidence)"
    mainClass.set("app.shiori.desktop.e2e.HostIsolationCheckKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    dependsOn(":source-host-native:hostDist")
    outputs.upToDateWhen { false }

    val uiClassLog = layout.buildDirectory.file("evidence/ui-classes.log").get().asFile
    val reportFile = rootProject.file("docs/evidence/t6r/ui-isolation-report.txt")
    val isolationData = rootProject.file("build/isolation-data")
    val hostClassLog = File(isolationData, "host/host-classes.log")

    systemProperty("shiori.hostDist", hostDistDir.absolutePath)
    systemProperty("shiori.dataDir", isolationData.absolutePath)
    systemProperty("shiori.host.xlog", "host-classes.log") // relative to <dataDir>/host
    jvmArgs("-Xlog:class+load=info:file=${uiClassLog.absolutePath}")

    doFirst {
        uiClassLog.parentFile.mkdirs()
        uiClassLog.delete()
        hostClassLog.delete()
        println("UI_CLASS_LOG=$uiClassLog")
        println("HOST_CLASS_LOG=$hostClassLog")
    }
    doLast {
        val forbiddenPrefixes = listOf(
            "android.",
            "xyz.nulldev.androidcompat.",
            "xyz.nulldev.ts.config.",
            "eu.kanade.tachiyomi.extension.",
            "suwayomi.tachidesk.",
        )
        val uiLines = uiClassLog.takeIf { it.isFile }?.readLines().orEmpty()
        val hostLines = hostClassLog.takeIf { it.isFile }?.readLines().orEmpty()

        fun loadedClasses(lines: List<String>): List<String> =
            lines.mapNotNull { line ->
                val match = Regex("\\[class,load\\] (\\S+) source:").find(line) ?: return@mapNotNull null
                match.groupValues[1]
            }

        fun suwayomiSourced(lines: List<String>): List<String> =
            lines.filter { it.contains("class,load") && it.contains("suwayomi.jar") }

        val uiClasses = loadedClasses(uiLines)
        val hostClasses = loadedClasses(hostLines)
        val uiForbidden = uiClasses.filter { cls -> forbiddenPrefixes.any { cls.startsWith(it) } }
        val uiSuwayomi = suwayomiSourced(uiLines)
        val hostForbidden = hostClasses.filter { cls -> forbiddenPrefixes.any { cls.startsWith(it) } }
        val hostSuwayomi = suwayomiSourced(hostLines)

        val report = buildString {
            appendLine("T6R UI isolation evidence")
            appendLine("uiClassLog=$uiClassLog")
            appendLine("hostClassLog=$hostClassLog")
            appendLine("uiClassesLoaded=${uiClasses.size}")
            appendLine("hostClassesLoaded=${hostClasses.size}")
            appendLine("uiForbiddenClassCount=${uiForbidden.size}")
            uiForbidden.take(20).forEach { appendLine("  uiForbidden=$it") }
            appendLine("uiClassesFromSuwayomiJar=${uiSuwayomi.size}")
            appendLine("hostForbiddenClassCount=${hostForbidden.size}")
            hostForbidden.take(30).forEach { appendLine("  hostForbidden=$it") }
            appendLine("hostClassesFromSuwayomiJar=${hostSuwayomi.size}")
            appendLine("result=${if (uiForbidden.isEmpty() && uiSuwayomi.isEmpty() && hostForbidden.isNotEmpty()) "PASS" else "FAIL"}")
        }
        reportFile.parentFile.mkdirs()
        reportFile.writeText(report)
        println(report)

        if (uiForbidden.isNotEmpty()) {
            throw GradleException(
                "UI process loaded ${uiForbidden.size} forbidden classes: ${uiForbidden.take(10)}",
            )
        }
        if (uiSuwayomi.isNotEmpty()) {
            throw GradleException(
                "UI process loaded ${uiSuwayomi.size} classes from suwayomi.jar: ${uiSuwayomi.take(5)}",
            )
        }
        if (hostForbidden.isEmpty()) {
            throw GradleException(
                "host class log shows no AndroidCompat/extension classes — positive control failed " +
                    "(host log: $hostClassLog)",
            )
        }
    }
}
