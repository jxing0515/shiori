package app.shiori.sourcehost

import app.shiori.sourcehost.api.PortConflictException
import app.shiori.sourcehost.suwayomi.SuwayomiProcess
import java.nio.file.Path

/**
 * Port-conflict acceptance: another process owns the target port and is not Suwayomi, so
 * [SuwayomiProcess.ensureStarted] must fail with [PortConflictException] instead of hanging
 * or binding a second instance.
 *
 * Usage: `... PortConflictCheck <jar> <dataDir> <occupiedPort>`
 */
object PortConflictCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val jar = args.getOrNull(0)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: SuwayomiProcess.locateJar()
        val dataDir = args.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: SuwayomiProcess.defaultDataDir()
        val port = args.getOrNull(2)?.toIntOrNull() ?: 4568

        println("PORT_CONFLICT_CHECK port=$port jar=$jar dataDir=$dataDir")
        val process = SuwayomiProcess(jarPath = jar, dataDir = dataDir, preferredPort = port)

        // Sanity: the port is served by something, but that something is not Suwayomi.
        println("PROBE_ON_OCCUPIED_PORT=${process.probe(port)}")

        try {
            process.ensureStarted()
            println("PORT_CONFLICT_FAIL host started unexpectedly on $port")
            kotlin.system.exitProcess(1)
        } catch (e: PortConflictException) {
            println("PORT_CONFLICT_OK port=${e.port}")
            println("MESSAGE=${e.message}")
        } catch (e: Throwable) {
            println("PORT_CONFLICT_FAIL wrong exception: ${e::class.java.name}: ${e.message}")
            kotlin.system.exitProcess(1)
        } finally {
            process.stop()
        }
    }
}
