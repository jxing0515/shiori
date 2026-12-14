// Shiori :source-api — JVM build of Komikku's extension ABI (`eu.kanade.tachiyomi.source.*`).
//
// Why a plain JVM module instead of an extra KMP target: the upstream sources mix Android
// imports into `commonMain` (`android.net.Uri` in Page, Context/SharedPreferences in
// ConfigurableSource, Application in HttpSource). A KMP `commonMain` cannot compile those
// against a JVM-only `:core-common`, and we refuse to ship a fake Android framework in the
// UI process (ADR-0001 D4/D5). So the module keeps the upstream packages, class names and
// signatures verbatim on the JVM and resolves `android.*` from an Android *compileOnly*
// stub jar: it is never on the runtime classpath. In the extension host process the real
// `android.*` classes come from Suwayomi's androidcompat, exactly as with the Android build.
//
// Ownership: T2 (ext-engineer). Consumers: :domain, :data, :desktop and any future
// source-host implementation. Extensions are compiled against the *Android* artifact; the
// classes below must stay signature-compatible with it (see source-api/ABI_MANIFEST.md).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

dependencies {
    // Upstream `source-api` exposes core-common utils through its public API surface
    // (logcat, QuerySanitizer, awaitSingle, network helpers, mihon.* extensions).
    api(projects.coreCommon)

    api(libs.bundles.serialization)
    api(libs.injekt)
    api(libs.rxjava)
    api(libs.okhttp)
    api(libs.jsoup)
    api(kotlin("reflect"))

    // `@Stable` on FilterList only; upstream also consumes it as compileOnly.
    compileOnly(libs.compose.runtime)

    // Android symbols referenced by upstream `commonMain` sources. COMPILE-ONLY: Gradle
    // keeps this off the runtime classpath, so no android.* bytecode reaches the UI process.
    // The host process gets real implementations from Suwayomi's androidcompat/stubs.
    compileOnly(projects.androidCompileStubs)

    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
