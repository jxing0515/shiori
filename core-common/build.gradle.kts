// Shiori :core-common — JVM port of Komikku `core:common`.
// Upstream package names (eu.kanade.tachiyomi.*, exh.*, tachiyomi.core.common.*, mihon.core.common.*)
// are kept verbatim so cherry-picks from komikku_img_upscale stay diff-clean.
// Android-only sources are NOT compiled here; each one is either replaced by a JVM
// equivalent (listed in PORT_MANIFEST.md) or deferred to a later milestone.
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
            // Upstream OkHttpExtensions.kt uses `context(_: Json)` (Kotlin 2.2 experimental).
            // Enabling the flag keeps that file verbatim instead of rewriting it.
            "-Xcontext-parameters",
        )
    }
}

dependencies {
    api(libs.bundles.coroutines)
    api(libs.bundles.serialization)
    // Provides `Dispatchers.Main` on the desktop JVM (Compose Desktop runs on the Swing EDT).
    // Upstream's CoroutinesExtensions.kt references it verbatim.
    implementation(libs.kotlinx.coroutines.swing)

    api(libs.okhttp)
    api(libs.okhttp.logging)
    api(libs.okhttp.dnsoverhttps)
    api(libs.okio)
    api(libs.rxjava)

    implementation(libs.jsoup)
    implementation(libs.natural.comparator)

    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
