pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
        // Compose Multiplatform artifacts prior to a stable release line.
        maven(url = "https://maven.pkg.jetbrains.space/public/p/compose/dev")
        // injekt / natural-comparator / UniFile are consumed from JitPack upstream too.
        maven(url = "https://www.jitpack.io")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
        maven(url = "https://maven.pkg.jetbrains.space/public/p/compose/dev")
        // injekt / natural-comparator / UniFile are consumed from JitPack upstream too.
        maven(url = "https://www.jitpack.io")
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Shiori"

include(":desktop")
include(":ui-komikku")

// T42: Compose-free seam/DTO layer (19 seams + models). The engine side compiles these without
// Compose; :ui-shiori exposes it with `api` so the package names stay where they were.
include(":engine-api")

// T43: the engine's object graph (ex-ShioriRuntime) — zero Compose. :desktop keeps only the
// Compose window and its UI adapters; :engine-server builds the same graph without a UI.
include(":engine-core")

// T44: the local HTTP surface the Electron shell speaks to (JDK HttpServer + Bearer token,
// 127.0.0.1 only). Zero Compose; the transport is the JDK's own server because Ktor is not in
// this machine's offline Gradle cache.
include(":engine-server")

// T4: Shiori desktop UI layer — ported presentation-core consumers (library/browse/search/detail)
// plus Shiori-owned DTOs, CompositionLocals and the in-memory demo catalogue seam.
include(":ui-shiori")

// T3: JVM ports of Komikku's data layer (no Android runtime on the classpath).
include(":core-common")
include(":core-archive")
include(":domain")
include(":data")
// T2: JVM build of the Komikku extension ABI (`eu.kanade.tachiyomi.source.*`), consumed by
// :domain/:data and :source-host; Android symbols come from a compile-only stub module.
include(":source-api")
include(":android-compile-stubs")

// T2: extension host — DTO boundary (:source-host-api) + Suwayomi child process adapter.
include(":source-host-api")
include(":source-host")

// T2R: lightweight extension host — AndroidCompat only (no Suwayomi server, no 4567).
include(":source-host-native")

// T6R: IPC between the UI process and the out-of-process extension host. Depends only on
// :source-host-api (zero-dependency DTOs) + kotlinx.serialization; no Android/Suwayomi class is
// visible to the UI classpath.
include(":source-host-ipc")
