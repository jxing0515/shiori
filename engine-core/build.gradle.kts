// Shiori :engine-core — the application's object graph, with no UI on the classpath.
//
// T43 (PLAN-desktop-shell-migration §4 phase 1): `ShioriRuntime` used to be the single
// composition root inside :desktop, so the engine could only be built by a module that also
// carried Compose, ui-komikku and the Compose window. The graph now lives here:
//
//  - zero Compose / ui-shiori / ui-komikku dependency — `grep 'androidx.compose' engine-core/src`
//    must stay at 0 (the T47 gate checks it again);
//  - `ShioriEngine.start()` is the production entry (RemoteSourceHost, out-of-process child JVM)
//    and `ShioriEngine.start(dataDir, host = ...)` injects any `SourceHostApi` (tests, the future
//    :engine-server `--host-fixture`), in which case no child host is launched and nothing is
//    fetched from the network;
//  - the 19 seams and their DTOs come from :engine-api; the real implementations (SQLDelight stores,
//    download engine, backup, extension manager) live here too.
//
// Dependency rule: only :data / :domain / :core-common / :source-host-ipc / :engine-api plus the
// JVM image pipeline (coil + okio) and injekt. Never :ui-shiori / :ui-komikku, never Compose.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // T43: `FakeSourceHost` (deterministic SourceHostApi) is shared by the engine's own tests and
    // by :desktop's Compose e2e tests, so it lives in the test-fixtures source set instead of
    // being duplicated or pulling :ui-shiori into the engine's test classpath.
    id("java-test-fixtures")
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

dependencies {
    // T43: seam/DTO contracts. `api` because ShioriEngine's public fields are typed with them
    // (`pageSource: ChapterPageSource`, `progressStore: ReaderProgressStore`, …).
    api(projects.engineApi)
    // T43: the extension-host client. `api` because `SourceHostApi` is part of the construction
    // contract (`ShioriEngine.start(host = …)`, `engine.host`); the `api` on :source-host-ipc
    // exposes the zero-dependency :source-host-api DTOs to consumers.
    api(projects.sourceHostIpc)

    // The real data layer the graph is built over (Komikku repositories + SQLDelight).
    implementation(projects.data)
    implementation(projects.domain)
    implementation(projects.coreCommon)
    // Upstream entities resolve custom-manga edits lazily through Injekt; the graph registers it.
    implementation(libs.injekt)
    // T5/T13 image pipeline: the reader's page/cover ImageLoader (memory + disk cache), and the
    // `file:` fetcher the JVM variant does not register by default.
    implementation(libs.coil.core)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okio)

    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The engine never needs a display; AWT image probes (fixtures, Coil decode) run headless.
    systemProperty("java.awt.headless", "true")
}
