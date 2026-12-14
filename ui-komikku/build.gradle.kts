plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

// Komikku UI that has been proven to compile on the JVM.
// Source files here are copies from komikku_img_upscale/presentation-core, see
// PORT_MANIFEST.md for the verbatim/adapted classification. Package names are
// intentionally kept as upstream (tachiyomi.presentation.core.*) so upstream
// cherry-picks stay diff-clean.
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
    api(compose.runtime)
    api(compose.foundation)
    api(compose.ui)
    api(compose.material3)
    api(compose.materialIconsExtended)
    // Upstream ported files carry @Preview annotations (tooling-preview, not tooling).
    api(compose.preview)
    // Badges.kt / EmptyScreen.kt use kotlinx.collections.immutable (upstream: kotlinx.immutables).
    api(libs.kotlinx.collections.immutable)
}
