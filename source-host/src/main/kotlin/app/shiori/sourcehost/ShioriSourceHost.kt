package app.shiori.sourcehost

import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.suwayomi.SuwayomiProcess
import app.shiori.sourcehost.suwayomi.SuwayomiSourceHost
import eu.kanade.tachiyomi.source.CatalogueSource
import java.nio.file.Path

/**
 * Convenience entry point for the UI/domain: one owned host handle that exposes both the
 * DTO API ([api]) and Komikku [CatalogueSource] views of every installed extension source.
 *
 * The UI must consume [api] (DTOs). The `catalogueSources()` view exists for the domain
 * layer, which keeps using Komikku's source contract.
 */
class ShioriSourceHost private constructor(
    val api: SuwayomiSourceHost,
) : AutoCloseable {

    suspend fun hostInfo(): HostInfo = api.hostInfo()

    suspend fun sources(): List<SourceDto> = api.listSources()

    /** Builds a Komikku CatalogueSource per installed source. */
    suspend fun catalogueSources(): List<CatalogueSource> =
        api.listSources().map { SuwayomiCatalogueSource(api, it) }

    /** Builds one CatalogueSource by host source id, or null when unavailable. */
    suspend fun catalogueSource(sourceId: String): CatalogueSource? =
        api.listSources().firstOrNull { it.id == sourceId }?.let { SuwayomiCatalogueSource(api, it) }

    override fun close() = api.close()

    companion object {
        /**
         * @param jarPath Suwayomi-Server fat jar (see [SuwayomiProcess.locateJar])
         * @param dataDir host data directory; Suwayomi keeps its DB/extensions under it
         * @param port the loopback port; Suwayomi's instance mutex is tied to 4567
         */
        fun create(
            jarPath: Path = SuwayomiProcess.locateJar(),
            dataDir: Path = defaultDataDir(),
            port: Int = SuwayomiProcess.DEFAULT_PORT,
        ): ShioriSourceHost {
            val process = SuwayomiProcess(jarPath = jarPath, dataDir = dataDir, preferredPort = port)
            return ShioriSourceHost(SuwayomiSourceHost(process))
        }

        /**
         * Default host data directory: Suwayomi's own (`%LOCALAPPDATA%/Tachidesk` et al).
         * Using it is what makes an existing install (extensions, library) reusable.
         */
        fun defaultDataDir(): Path = SuwayomiProcess.defaultDataDir()
    }
}
