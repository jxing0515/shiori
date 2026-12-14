package app.shiori.engine.server

import java.io.IOException
import java.io.PrintStream
import kotlin.system.exitProcess

/**
 * Process entry point of the engine (`--port/--token/--data-dir/--host-fixture`).
 *
 * Contract with the Electron shell (also documented in `docs/tasks/T44-engine-server.md`):
 *
 *  - **stdout is reserved for exactly one line**: the JSON handshake, printed after the socket is
 *    bound, the shelf is loaded and before serving continues. Engine logs go to stderr
 *    (`shiori.log.JvmLog` writes there by design), so a shell can treat the first stdout line as
 *    "engine ready" without filtering.
 *  - The process exits when stdin reaches EOF (the parent died or closed the pipe), on SIGINT/
 *    SIGTERM (shutdown hook), or when the enclosing JVM exits.
 *  - Exit codes: `0` normal, `1` startup failure (bind/engine/data dir), `2` bad command line.
 *
 * [run] exists so the handshake/stdout contract is testable in-process: the test captures the
 * stream and drives the running server inside [block] — no second JVM is started by the test.
 */
object EngineServerMain {

    const val EXIT_OK: Int = 0
    const val EXIT_FAILURE: Int = 1
    const val EXIT_USAGE: Int = 2

    @JvmStatic
    fun main(args: Array<String>) {
        val code = run(args, System.out) { server ->
            // Ctrl+C / task kill / parent exit: close the engine in the documented order.
            Runtime.getRuntime().addShutdownHook(Thread({ server.close() }, "shiori-engine-shutdown"))
            awaitParentExit()
        }
        exitProcess(code)
    }

    /**
     * Testable core: parses [args], starts the server, prints the handshake line to [out], then
     * invokes [block] while the server is live and closes it afterwards.
     */
    fun run(args: Array<String>, out: PrintStream, block: (EngineServer) -> Unit): Int {
        val options = try {
            EngineServerOptions.parse(args)
        } catch (e: OptionException) {
            System.err.println("shiori-engine: ${e.message}")
            System.err.println(EngineServerOptions.usage())
            return EXIT_USAGE
        }
        if (options.help) {
            out.println(EngineServerOptions.usage())
            out.flush()
            return EXIT_OK
        }

        val server = try {
            EngineServer.start(options)
        } catch (t: Throwable) {
            System.err.println("shiori-engine: 启动失败：${t::class.java.simpleName}: ${t.message}")
            t.printStackTrace(System.err)
            return EXIT_FAILURE
        }

        try {
            // Exactly one stdout line; no pretty printing, no other stdout output anywhere.
            out.print(server.handshakeLine() + "\n")
            out.flush()
            block(server)
            return EXIT_OK
        } catch (t: Throwable) {
            System.err.println("shiori-engine: 运行中断：${t::class.java.simpleName}: ${t.message}")
            t.printStackTrace(System.err)
            return EXIT_FAILURE
        } finally {
            server.close()
        }
    }

    /**
     * Blocks until stdin closes. Electron keeps the engine's stdin pipe open for the process
     * lifetime and lets it close on parent exit; a terminal run waits for Ctrl+C (shutdown hook
     * closes the server) or EOF (`Ctrl+Z`/`Ctrl+D`).
     */
    private fun awaitParentExit() {
        try {
            while (System.`in`.read() != -1) {
                // Discard keep-alive bytes; only EOF matters.
            }
        } catch (_: IOException) {
            // Pipe closed: same outcome as EOF.
        }
    }
}
