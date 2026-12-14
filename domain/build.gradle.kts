// Shiori :domain — JVM port of Komikku `domain`.
// Upstream package names (tachiyomi.domain.*, mihon.domain.*, exh.source.*) are kept verbatim.
// `kotlin("android")` + sqldelight-android-paging were replaced by kotlin-jvm +
// androidx.paging:paging-common (Paging 3 core publishes a real JVM variant).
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
    // source-api JVM target is owned by T2 (ext-engineer). Consumed, never modified here.
    api(projects.sourceApi)
    implementation(projects.coreCommon)

    api(libs.bundles.coroutines)
    api(libs.bundles.serialization)

    api(libs.paging.common)
    implementation(libs.injekt)

    // Upstream uses `compileOnly(compose.runtime.annotation)`; the annotation itself
    // (androidx.compose.runtime.Immutable) ships inside Compose runtime.
    compileOnly(libs.compose.runtime)

    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
