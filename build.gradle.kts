// Shiori — desktop manga reader, forked from komikku_img_upscale (Komikku).
// Root build script: declares plugin versions once, applies nothing at the root.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.compose) apply false
}

/**
 * One-command gate for the reader milestone (T5), used by the T6/T7 integration work:
 *
 *   ./gradlew verifyReader
 *
 * Runs the reader's UI/Coil tests, the desktop data-layer tests (progress survives a restart,
 * T13 offline reading), the end-to-end reader screens (T6 chain + T13 offline screenshots)
 * and the modules the reader builds on, so a regression in the ports blocks the integration
 * instead of being discovered at runtime.
 */
tasks.register("verifyReader") {
    group = "verification"
    description = "T5/T13 gate: reader UI/Coil tests + progress/offline persistence + reader E2E screens"
    dependsOn(
        ":ui-shiori:test",
        ":desktop:test",
        ":desktop:uiE2eTest",
        ":data:test",
        ":core-common:test",
        ":core-archive:test",
        ":desktop:classes",
    )
}

/**
 * T6 integration gate — one command, all green:
 *
 *   ./gradlew verifyIntegration
 *
 * Runs every module's unit tests plus the offline end-to-end tests:
 *
 *  - `:desktop:test`            wiring tests (sourceKey, chapter URL round-trip, DB restart,
 *                               DataLocator precedence) and the T5 reader progress tests;
 *  - `:desktop:uiE2eTest`       real Compose screens + real SQLite + fake host: browse -> search ->
 *                               detail -> reader -> add to library -> restart -> still there;
 *  - `:ui-shiori:test`          the T4/T5 screen and reader suites;
 *  - `:data`/`:core-common`/`:core-archive`/`:domain`/...  the JVM ports.
 *
 * Network-dependent acceptance (`:desktop:runE2E`, `:source-host-native:nativeSmoke`) is NOT part
 * of this gate on purpose: it needs a live extension source. It is run separately and its report
 * is checked in under `docs/evidence/t6/`.
 */
val verifyIntegration = tasks.register("verifyIntegration") {
    group = "verification"
    description = "T6 gate: all module tests + offline end-to-end UI test + app classes"
    dependsOn(":desktop:uiE2eTest", ":desktop:classes", ":source-host-native:classes")
}

/**
 * Release check — everything `build` covers, plus the two flows that need a real runtime:
 *
 *   ./gradlew build publishCheck
 *
 * `:desktop:hostTest` needs suwayomi.jar (about 174 MB, a third-party runtime that is not in
 * this repository). When it is missing the task fails with the paths it tried instead of being
 * skipped silently, so a release check can never pass by omission.
 */
tasks.register("publishCheck") {
    group = "verification"
    description = "Release check: UI e2e + out-of-process host lifecycle (needs suwayomi.jar)"
    dependsOn(":desktop:uiE2eTest", ":desktop:hostTest")
}

gradle.projectsEvaluated {
    rootProject.subprojects.sortedBy { it.path }.forEach { sub ->
        sub.tasks.findByName("test")?.let { testTask ->
            verifyIntegration.configure { dependsOn(testTask) }
        }
    }
}
