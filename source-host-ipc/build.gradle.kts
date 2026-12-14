// Shiori :source-host-ipc — wire protocol + client for the out-of-process extension host.
//
// T6R (ADR-0005): the UI process must never load android.*, androidcompat, suwayomi classes or
// extension jars. The host runs in its own JVM; this module defines the framed JSON protocol
// (plus a binary frame for image bytes) and the `RemoteSourceHost` client that implements
// `SourceHostApi`.
//
// Dependency rule: only :source-host-api (zero-dependency DTOs) + coroutines + kotlinx.serialization.
// Nothing here may touch Android/Suwayomi types.

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    }
}

dependencies {
    api(projects.sourceHostApi)
    api(libs.bundles.coroutines)
    implementation(libs.bundles.serialization)

    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
