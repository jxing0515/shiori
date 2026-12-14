// Shiori :engine-api — Compose-free seam/DTO layer shared by the engine and the UI.
//
// T42 (Electron 阶段 1 的前置): the 19 UI seams (`app.shiori.ui.data.*`, the reader's page/progress
// seams, the settings seams) plus their DTOs used to live in `:ui-shiori`, which drags in Compose
// Multiplatform, Coil and Skia. An engine process (`:engine-server` in PLAN-desktop-shell-migration
// §4) must be able to compile and run these contracts **without loading any Compose class**, so
// they moved here.
//
// Hard rules for this module (checked by T42's acceptance, keep them true):
//   - only the `kotlin-jvm` plugin — no Compose, no Coil, no serialization;
//   - the only dependency is kotlinx-coroutines-core (seams expose StateFlow);
//   - no Compose / Coil / Android imports anywhere under src/ (the exact grep and its result
//     are recorded in docs/tasks/T42-engine-api.md).
//
// Package names are unchanged on purpose: the move is a module boundary, not an API rename, so
// no UI file needed an edit.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

dependencies {
    api(libs.kotlinx.coroutines.core)
}
