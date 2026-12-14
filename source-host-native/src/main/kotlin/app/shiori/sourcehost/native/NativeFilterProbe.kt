package app.shiori.sourcehost.native

import app.shiori.sourcehost.native.filters.SourceFilterMapper
import kotlinx.coroutines.runBlocking
import java.nio.file.Paths

/**
 * Diagnostic entry point: prints the filter tree of every loaded source, so the mapping
 * covers real extensions rather than only synthetic tests.
 *
 * Usage: ./gradlew :source-host-native:nativeFilterProbe [-PnativeFilterSource=<name substring>]
 */
fun main() {
    val extDir = System.getProperty("shiori.native.extDir")
        ?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: ExtensionLoader.defaultExtensionsDir()
    val only = System.getProperty("shiori.native.filterSource")?.takeIf { it.isNotBlank() }

    val host = NativeSourceHost(extDir, AndroidCompatRuntime())
    try {
        runBlocking {
            host.start()
            val sources = host.listSources()
            println("sources=${sources.size}")
            for (source in sources) {
                if (only != null && !source.name.contains(only, ignoreCase = true)) continue
                val filters = host.filters(source.id)
                println("== ${source.name} (id=${source.id}) filters=${filters.filters.size} ==")
                print(SourceFilterMapper.describe(filters))
            }
            host.filterFailures().forEach { println("FILTER_FAILURE $it") }
        }
    } finally {
        host.close()
    }
}
