package app.shiori.sourcehost

import app.shiori.sourcehost.suwayomi.SuwayomiProcess
import app.shiori.sourcehost.suwayomi.SuwayomiSourceHost
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

/**
 * Lifecycle acceptance for the managed host path: start Suwayomi as a child, probe it,
 * list sources, stop it gracefully, and verify the process is gone.
 *
 * Only meaningful when port 4567 is free: when an external Suwayomi already owns it the
 * process is reused (`managed=false`) and this check reports the reuse instead, which is
 * the other half of the contract.
 *
 * Usage: `java -cp <runtime classpath> app.shiori.sourcehost.ManagedHostCheck <jar> <dataDir> [port]`
 */
object ManagedHostCheck {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val jar = args.getOrNull(0)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: SuwayomiProcess.locateJar()
        val dataDir = args.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: SuwayomiProcess.defaultDataDir()
        val port = args.getOrNull(2)?.toIntOrNull() ?: SuwayomiProcess.DEFAULT_PORT

        println("MANAGED_CHECK_START jar=$jar dataDir=$dataDir port=$port")
        val process = SuwayomiProcess(jarPath = jar, dataDir = dataDir, preferredPort = port)
        val api = SuwayomiSourceHost(process)

        var startedManaged = false
        try {
            val info = api.start()
            startedManaged = info.managed
            println(
                "HOST_STARTED managed=${info.managed} port=${info.port} " +
                    "server=${info.serverVersion} baseUrl=${info.baseUrl}",
            )

            val sources = api.listSources()
            println("SOURCES=${sources.size} names=${sources.joinToString("|") { it.displayName }}")

            val probeBeforeStop = process.probe(info.port)
            println("PROBE_BEFORE_STOP=$probeBeforeStop")
        } finally {
            api.close()
        }

        // Give the OS/JVM a moment to release the port, then verify.
        Thread.sleep(1500)
        val probeAfterStop = process.probe(port)
        println("PROBE_AFTER_STOP=$probeAfterStop")
        println("MANAGED_WAS=$startedManaged")
        if (startedManaged) {
            val ok = probeAfterStop == null
            println(if (ok) "MANAGED_CHECK_OK graceful-stop verified" else "MANAGED_CHECK_FAIL port still served")
            if (!ok) kotlin.system.exitProcess(1)
        } else {
            println("MANAGED_CHECK_REUSED external host left running (not killed by Shiori)")
        }
    }
}
