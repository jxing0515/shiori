// Shiori :core-archive — JVM port of Komikku `core:archive`.
// Upstream relied on libarchive (JNI) + ParcelFileDescriptor + Android Keystore;
// the desktop port uses java.util.zip / java.nio.file (CBZ/ZIP first, ADR-0001 D3).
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
    implementation(projects.coreCommon)

    implementation(libs.jsoup)
    implementation(libs.injekt)

    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
