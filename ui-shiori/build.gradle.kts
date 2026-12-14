import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

// Shiori desktop UI layer (M1).
//
// Contents:
//  - app.shiori.ui.screens : library, browse, source browse, search, manga detail, about
//  - app.shiori.ui.platform: LocalContext replacements (LocalShioriHost / Strings / Images / Notifier)
//  - app.shiori.ui.data    : the in-memory demo catalogue + Compose-only presentation state
//
// T42: the seam interfaces and their DTOs — `app.shiori.ui.data` (19 seams), `app.shiori.ui.model`,
// the reader's page/progress seams and the settings seams/keys — now live in `:engine-api`
// (Compose-free) and are re-exported here with `api(projects.engineApi)`. Package names did not
// change, so no screen needed an edit.
//
// It depends on :ui-komikku (verbatim Komikku presentation-core components) and never on
// :domain/:data/:source-api, so integrating the real data layer means writing an adapter,
// not rewriting screens.
kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
        )
    }
}

dependencies {
    // T42: Compose-free seam/DTO module (19 seams + models). `api` keeps them on the UI's public
    // classpath so :desktop keeps seeing the same types it implemented before the move.
    api(projects.engineApi)
    api(projects.uiKomikku)
    api(compose.runtime)
    api(compose.foundation)
    api(compose.ui)
    api(compose.material3)
    api(compose.materialIconsExtended)
    api(libs.kotlinx.coroutines.core)
    // T5 reader: Coil 3's JVM/desktop variant (SkiaImageDecoder + FileUriFetcher).
    // The concrete ImageLoader (memory + disk cache) is built by the desktop host and handed
    // to the UI through app.shiori.ui.reader.LocalShioriImageLoader, so tests can substitute one.
    api(libs.coil.compose)
    // Directly used for the fallback ImageLoader (FileUriFetcher is not a default component of
    // the JVM variant, so local `file:` pages need it registered explicitly).
    api(libs.coil.core)

    // Compose Multiplatform desktop UI test harness (JUnit4 runner, configured below).
    testImplementation(compose.desktop.uiTestJUnit4)
    // Skiko native binaries for the test JVM (the UI test harness does not pull them itself).
    testImplementation(compose.desktop.currentOs)
    testImplementation(libs.junit4)
    // Tests build/inspect a real Coil ImageLoader (decode + memory/disk cache assertions).
    testImplementation(libs.coil.core)
}

// The UI flow test is JUnit4 (Compose Multiplatform's harness); keep that local to this module.
tasks.withType<Test>().configureEach {
    useJUnit()
    // Screenshot test writes its evidence into the repository's docs/evidence directory.
    systemProperty("shiori.evidenceDir", rootProject.file("docs/evidence").absolutePath)
}
