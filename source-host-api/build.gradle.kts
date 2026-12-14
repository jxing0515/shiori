// Shiori :source-host-api — the only surface UI/domain code is allowed to import.
//
// ADR-0001 D5: the host process and the UI process exchange DTOs, never Komikku
// source-api types. Keeping this module dependency-free is what makes that boundary
// enforceable: nothing here can reference `eu.kanade.tachiyomi.source.*`.
//
// Implementation lives in :source-host (Suwayomi process + GraphQL + CatalogueSource
// adapter). UI/domain depend on this module only.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())

    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlin.time.ExperimentalTime")
    }
}
