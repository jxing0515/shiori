// Shiori :android-compile-stubs — compile-time-only Android symbol stubs for the JVM build
// of :source-api.
//
// Contract (ADR-0001 D4/D5):
//   * This module is consumed exclusively through `compileOnly`. It is never on any
//     runtime classpath, so the UI process cannot load android.* bytecode from here.
//   * It declares signatures only; the host process gets real implementations from
//     Suwayomi's `xyz.nulldev.androidcompat` when extensions are loaded there.
//   * It exists because upstream `source-api` mixes `android.net.Uri` / `Context` /
//     `SharedPreferences` into `commonMain`. Keeping the signatures identical to the
//     Android artifact is a hard requirement for extension ABI compatibility, so the
//     symbols must be resolvable at compile time.
//
// Keep this list minimal: add a class here only when a ported file genuinely references it.
plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}
