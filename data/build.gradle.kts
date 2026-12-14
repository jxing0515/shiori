// Shiori :data — JVM port of Komikku `data`.
// SQLDelight Android driver -> SQLDelight JDBC driver (`sqlite-driver`) on top of
// xerial sqlite-jdbc 3.50.3.0. Single-writer + WAL (ADR-0001 R5).
// Upstream package name `tachiyomi.data` and every repository implementation name
// are kept verbatim so `:domain`'s repository interfaces keep the same signatures.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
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

sqldelight {
    databases {
        create("Database") {
            packageName.set("tachiyomi.data")
            dialect(libs.sqldelight.dialect.sql)
        }
    }
}

dependencies {
    implementation(projects.sourceApi)
    implementation(projects.domain)
    implementation(projects.coreCommon)
    // Reading chapters stored as Komikku-style `.cbz` archives (PLAN §4.3: read side accepts
    // both loose pages and archives; Shiori still writes loose pages only).
    implementation(projects.coreArchive)
    // T11: updates/stats talk to sources only through the host DTO boundary (IPC in the app).
    implementation(projects.sourceHostApi)

    implementation(libs.bundles.serialization)
    implementation(libs.okio)
    implementation(libs.paging.common)

    api(libs.sqldelight.runtime)
    api(libs.sqldelight.coroutines)
    api(libs.sqldelight.sqlite.driver)
    runtimeOnly(libs.sqlite.jdbc)

    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Keep the test JVM honest: fail fast if anything drags an Android class in.
    systemProperty("java.awt.headless", "true")
}

// The JDBC sqlite version is part of the T3 verified matrix (3.50.3.0, see _spike/sql).
// SQLDelight's `sqlite-driver:2.2.1` asks for a newer xerial build, so pin the one that was
// actually proven on this machine and keep the runtime identical across dev/packaging.
configurations.configureEach {
    resolutionStrategy {
        force("org.xerial:sqlite-jdbc:${libs.versions.sqliteJdbc.get()}")
    }
}