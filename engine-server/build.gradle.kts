// Shiori :engine-server — the local HTTP surface over the engine object graph.
//
// T44 (PLAN-desktop-shell-migration §4 phase 1): the Electron renderer talks to the JVM engine
// over `127.0.0.1:<random port>` + a Bearer token. Ktor is not in this machine's offline Gradle
// cache and the task forbids new external dependencies, so the transport is the JDK's own
// `com.sun.net.httpserver`; JSON is kotlinx-serialization-json (already in the version catalog,
// used by :source-host-ipc).
//
// Dependency rule: :engine-core (the graph) only — never Compose / :ui-shiori / :ui-komikku.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // `installDist` produces a runnable distribution (bin/ + lib/*.jar) so the Electron shell can
    // spawn `java -cp "lib/*" app.shiori.engine.server.EngineServerMain …` without Gradle.
    application
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

application {
    mainClass.set("app.shiori.engine.server.EngineServerMain")
    applicationName = "shiori-engine"
}

dependencies {
    // The object graph + the 19 seam implementations. :engine-api and :source-host-api are
    // exposed through its `api` dependencies (docs/tasks/T43-engine-core.md §8.1).
    implementation(projects.engineCore)
    // T55: read the persisted chapter row back after a progress write (`ReaderProgressStore` alone
    // cannot express "no row" vs. `lastPageRead=0`, and does not carry `Chapter.read`). Same
    // database the engine writes; no second store, no write access from this module. `:domain`
    // supplies the repository interfaces that `:data` implements (it redeclares them in its own
    // package like upstream, and `:data` keeps that dependency `implementation`).
    implementation(projects.data)
    implementation(projects.domain)
    // Wire JSON — already cached in the catalog (no new external dependency).
    implementation(libs.kotlinx.serialization.json)

    // The deterministic in-process extension host the HTTP tests inject (no child JVM, no network).
    testImplementation(testFixtures(projects.engineCore))
    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
    // Keep extension-directory resolution off the machine's real %LOCALAPPDATA%\Tachidesk even
    // though the tests inject their own host: this property is the documented override.
    systemProperty(
        "shiori.extensionsDir",
        layout.buildDirectory.dir("test-extensions").get().asFile.absolutePath,
    )
}
