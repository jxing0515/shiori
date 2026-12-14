// Shiori :source-host — Suwayomi child process + GraphQL client + Komikku CatalogueSource adapter.
//
// ADR-0001 D5: the host is a separate JVM process started from Suwayomi-Server's fat jar.
// Nothing in this module touches android.*; extensions are executed by Suwayomi itself.
// UI/domain never import this module's source-api types — they consume :source-host-api DTOs.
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
    api(projects.sourceHostApi)
    implementation(projects.sourceApi)
    implementation(projects.coreCommon)

    implementation(libs.bundles.coroutines)
    implementation(libs.bundles.serialization)
    implementation(libs.okhttp)
}

// Extension-host acceptance for the Suwayomi/GraphQL comparison path (moved out of :desktop in T6:
// the app now uses :source-host-native). Usage:
//   ./gradlew :source-host:extSmoke [-PshioriSuwayomiJar=<path>] [-PshioriSearch=<query>]
tasks.register<JavaExec>("extSmoke") {
    group = "verification"
    description = "End-to-end Suwayomi host check (list sources / search / chapters / pages / image)"
    mainClass.set("app.shiori.sourcehost.smoke.ExtSmokeKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = rootProject.projectDir
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    systemProperty("shiori.extSmoke", "true")
    systemProperty(
        "shiori.extSmokeReport",
        rootProject.file("docs/evidence/ext-host-smoke-report.txt").absolutePath,
    )
    System.getenv("SHIORI_SUWAYOMI_JAR")?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.suwayomi.jar", it)
    }
    project.findProperty("shioriSuwayomiJar")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.suwayomi.jar", it)
    }
    project.findProperty("shioriSearch")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.extSmoke.query", it)
    }
    project.findProperty("shioriSuwayomiDataDir")?.toString()?.takeIf { it.isNotBlank() }?.let {
        systemProperty("shiori.suwayomi.dataDir", it)
    }
}

// Lifecycle acceptance: start the host as a managed child, probe, list, stop gracefully.
// Usage: ./gradlew :source-host:managedCheck [-PmanagedDataDir=<dir>]
tasks.register<JavaExec>("managedCheck") {
    group = "verification"
    description = "Start/probe/list/stop the Suwayomi host as a managed child process"
    mainClass.set("app.shiori.sourcehost.ManagedHostCheck")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    args = listOf(
        System.getenv("SHIORI_SUWAYOMI_JAR") ?: "",
        project.findProperty("managedDataDir")?.toString() ?: "",
        "4567",
    )
}

// Port-conflict acceptance: target port owned by a non-Suwayomi service -> PortConflictException.
// Usage: start any HTTP server on 4568 first, then ./gradlew :source-host:portConflictCheck
tasks.register<JavaExec>("portConflictCheck") {
    group = "verification"
    description = "Verify PortConflictException when the host port is owned by another service"
    mainClass.set("app.shiori.sourcehost.PortConflictCheck")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
    args = listOf(
        System.getenv("SHIORI_SUWAYOMI_JAR") ?: "",
        project.findProperty("managedDataDir")?.toString() ?: "",
        project.findProperty("conflictPort")?.toString() ?: "4568",
    )
}
