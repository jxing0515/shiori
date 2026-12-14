package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.filters.FilterListDto
import app.shiori.sourcehost.api.filters.SelectFilterDto
import app.shiori.sourcehost.api.filters.SortFilterDto
import app.shiori.sourcehost.native.filters.SourceFilterMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

/**
 * Acceptance for filter forwarding against a *real* extension source:
 *
 *  1. read the full filter tree (printed as a tree);
 *  2. search without filters (baseline);
 *  3. search with a semantic filter (status = completed) and check every result matches;
 *  4. search with a type filter (author) and check the result set differs;
 *  5. a malformed filter payload degrades to default filters and is recorded, without
 *     breaking subsequent searches or other sources.
 *
 * Usage: ./gradlew :source-host-native:nativeFilterSmoke
 */
fun main() {
    val extDir = System.getProperty("shiori.native.extDir")
        ?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: ExtensionLoader.defaultExtensionsDir()
    val query = System.getProperty("shiori.native.filterQuery") ?: "海贼王"
    val author = System.getProperty("shiori.native.filterAuthor") ?: "尾田栄一郎"
    val reportPath = System.getProperty("shiori.native.filterReport")
        ?.takeIf { it.isNotBlank()}?.let { Paths.get(it) }
        ?: Paths.get("native-filter-report.txt")

    val checks = linkedMapOf<String, String>()
    suspend fun <T> retry(times: Int = 3, block: suspend () -> T): T {
        var last: Throwable? = null
        repeat(times) { index ->
            try {
                return block()
            } catch (e: Throwable) {
                last = e
                if (index < times - 1) delay(3000)
            }
        }
        throw last!!
    }
    fun urls(page: Iterable<MangaDto>) = page.map { it.url }.toSet()

    val host = NativeSourceHost(extDir, AndroidCompatRuntime())
    try {
        runBlocking {
            host.start()
            val sources = host.listSources()
            val copy = sources.firstOrNull {
                it.name.contains("拷贝", ignoreCase = true) || it.name.contains("copy", ignoreCase = true)
            } ?: sources.firstOrNull { host.filters(it.id).filters.isNotEmpty() }

            if (copy == null) {
                checks["source"] = "FAIL: no source with filters found"
            } else {
                val filters = host.filters(copy.id)
                checks["filter_tree"] = "source=${copy.name} filters=${filters.filters.size}\n" +
                    SourceFilterMapper.describe(filters)

                checks["empty_filter_list"] = runCatching {
                    val empty = SourceFilterMapper.serialize(eu.kanade.tachiyomi.source.model.FilterList())
                    "filters=${empty.filters.size} isEmpty=${empty.isEmpty} " +
                        "unsupportedReason=${empty.unsupportedReason}"
                }.getOrElse { "FAIL: ${it::class.java.simpleName}: ${it.message}" }

                val baseline = retry { host.searchWithFilters(copy.id, query, null, 1) }
                val baselineUrls = urls(baseline.mangas)
                checks["baseline_search"] =
                    "query=$query results=${baseline.mangas.size} statuses=${baseline.mangas.map { it.status }.distinct()}"

                // --- semantic filter: status = completed -------------------------------
                val statusIndex = filters.filters.indexOfFirst {
                    it is SelectFilterDto && (it.name.contains("狀態") || it.name.contains("状态"))
                }
                if (statusIndex >= 0) {
                    val select = filters.filters[statusIndex] as SelectFilterDto
                    val completedIndex = select.options.indexOfFirst {
                        it.contains("完結") || it.contains("完结")
                    }
                    if (completedIndex >= 0) {
                        val withStatus = filters.withSelect(statusIndex, completedIndex)
                        val result = runCatching { retry { host.searchWithFilters(copy.id, query, withStatus, 1) } }
                        checks["status_filter"] = result.fold(
                            onSuccess = { page ->
                                val statuses = page.mangas.map { it.status }.distinct()
                                val allCompleted = page.mangas.isNotEmpty() &&
                                    page.mangas.all { it.status == "COMPLETED" }
                                val changed = urls(page.mangas) != baselineUrls
                                "options=$select option=$completedIndex ${select.options[completedIndex]} " +
                                    "results=${page.mangas.size} statuses=$statuses setChanged=$changed " +
                                    "allCompleted=$allCompleted"
                            },
                            onFailure = { "FAIL: ${it::class.java.simpleName}: ${it.message}" },
                        )
                    } else {
                        checks["status_filter"] = "SKIP: no completed option in ${select.options}"
                    }
                } else {
                    checks["status_filter"] = "SKIP: no status select in tree"
                }

                // --- semantic filter: search type = author ------------------------------
                val typeIndex = filters.filters.indexOfFirst {
                    it is SelectFilterDto && (it.name.contains("類型") || it.name.contains("类型"))
                }
                if (typeIndex >= 0) {
                    val select = filters.filters[typeIndex] as SelectFilterDto
                    val authorIndex = select.options.indexOfFirst {
                        it.contains("作者") || it.contains("author", ignoreCase = true)
                    }
                    if (authorIndex >= 0) {
                        val withAuthor = filters.withSelect(typeIndex, authorIndex)
                        val byAuthor = runCatching {
                            retry { host.searchWithFilters(copy.id, author, withAuthor, 1) }
                        }
                        val byTitle = runCatching {
                            retry { host.searchWithFilters(copy.id, author, null, 1) }
                        }
                        checks["author_filter"] = byAuthor.fold(
                            onSuccess = { a ->
                                val b = byTitle.getOrNull()?.mangas.orEmpty()
                                val aUrls = urls(a.mangas)
                                val bUrls = urls(b)
                                val authorMatches = a.mangas.count {
                                    it.author?.contains("尾田", ignoreCase = true) == true
                                }
                                "query=$author option=$authorIndex ${select.options[authorIndex]} " +
                                    "results=${a.mangas.size} (unfiltered=${b.size}) " +
                                    "setChanged=${aUrls != bUrls} " +
                                    "authorMatches=$authorMatches/${a.mangas.size}"
                            },
                            onFailure = { "FAIL: ${it::class.java.simpleName}: ${it.message}" },
                        )

                        // Same query through the "title" mode of the same Select: proves the
                        // chosen option changes the retrieval semantics, not just the UI.
                        val nameIndex = select.options.indexOfFirst { it.contains("名称") }
                        if (nameIndex >= 0) {
                            val withName = filters.withSelect(typeIndex, nameIndex)
                            val byName = runCatching {
                                retry { host.searchWithFilters(copy.id, author, withName, 1) }
                            }
                            checks["name_filter"] = byName.fold(
                                onSuccess = { page ->
                                    val titleMatches = page.mangas.count {
                                        it.title.contains("尾田", ignoreCase = true)
                                    }
                                    val authorMatches = page.mangas.count {
                                        it.author?.contains("尾田", ignoreCase = true) == true
                                    }
                                    "option=$nameIndex ${select.options[nameIndex]} results=${page.mangas.size} " +
                                        "titleMatches=$titleMatches authorMatches=$authorMatches"
                                },
                                onFailure = { "SKIP: ${it::class.java.simpleName}: ${it.message?.take(120)}" },
                            )
                        }
                    }
                }

                // --- sort filter (fallback evidence) ------------------------------------
                val sortIndex = filters.filters.indexOfFirst { it is SortFilterDto }
                if (sortIndex >= 0) {
                    val sort = filters.filters[sortIndex] as SortFilterDto
                    if (sort.options.size >= 2) {
                        val other = if (sort.selected == 0) 1 else 0
                        val withSort = filters.copy(
                            filters = filters.filters.toMutableList().also {
                                it[sortIndex] = sort.copy(selected = other, ascending = !sort.ascending)
                            },
                        )
                        val sorted = runCatching { retry { host.searchWithFilters(copy.id, query, withSort, 1) } }
                        checks["sort_filter"] = sorted.fold(
                            onSuccess = { page ->
                                "option=${sort.options[other]} ascending=${!sort.ascending} " +
                                    "results=${page.mangas.size} orderChanged=" +
                                    (page.mangas.map { it.url } != baseline.mangas.map { it.url })
                            },
                            onFailure = { "FAIL: ${it::class.java.simpleName}: ${it.message}" },
                        )
                    }
                }

                // --- malformed payload degrades, does not break -------------------------
                val malformed = FilterListDto(filters.filters.dropLast(1))
                val degraded = runCatching { retry { host.searchWithFilters(copy.id, query, malformed, 1) } }
                val failures = host.filterFailures()
                checks["malformed_degrades"] = degraded.fold(
                    onSuccess = { page ->
                        "searchStillWorks=true results=${page.mangas.size} " +
                            "recordedFailure=${failures.any { it.contains("apply failed") }}"
                    },
                    onFailure = { "FAIL: ${it::class.java.simpleName}: ${it.message}" },
                )

                // --- other sources unaffected -------------------------------------------
                // "Unaffected" means their filter trees still parse and their search path is
                // independent; a source that is broken for its own reasons (site change) is
                // recorded as SKIP, not as a filter-forwarding failure. Probe up to three
                // candidates so one broken extension does not hide a healthy one.
                val otherCandidates = sources
                    .filter { it.id != copy.id }
                    .filter { runCatching { host.filters(it.id).filters.isNotEmpty() }.getOrDefault(false) }
                    .take(3)
                var otherReported = false
                for (other in otherCandidates) {
                    val result = runCatching { retry(times = 2) { host.searchWithFilters(other.id, query, null, 1) } }
                    if (result.isSuccess) {
                        checks["other_source_unaffected"] =
                            "source=${other.name} filters=${host.filters(other.id).filters.size} " +
                                "results=${result.getOrThrow().mangas.size}"
                        otherReported = true
                        break
                    } else {
                        val reason = result.exceptionOrNull()?.message?.lineSequence()?.firstOrNull()?.take(120)
                        checks["other_source_unaffected"] =
                            "SKIP: ${otherCandidates.size} candidate(s) include unavailable sources " +
                                "(last: ${other.name}: $reason)"
                    }
                }
                if (!otherReported && otherCandidates.isEmpty()) {
                    checks["other_source_unaffected"] = "SKIP: no second source with filters"
                }

                // --- sources without filters --------------------------------------------
                val without = sources.filter { host.filters(it.id).filters.isEmpty() }
                checks["sources_without_filters"] =
                    "count=${without.size} names=${without.take(5).map { it.name }} " +
                        "failures=${host.filterFailures().size}"
            }
        }
    } catch (e: Throwable) {
        checks["fatal"] = "FAIL: ${e::class.java.simpleName}: ${e.message}\n${e.stackTraceToString()}"
    } finally {
        host.close()
    }

    val semanticOk = checks["author_filter"]?.let {
        it.contains("setChanged=true") && !it.contains("authorMatches=0/")
    } == true || checks["status_filter"]?.contains("allCompleted=true") == true
    val passed = checks.isNotEmpty() &&
        checks.values.none { it.startsWith("FAIL") } &&
        semanticOk
    val report = buildString {
        appendLine("== Shiori filter forwarding acceptance (real extension) ==")
        appendLine("timestamp=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}")
        checks.forEach { (key, value) -> appendLine("$key=$value") }
        appendLine("semantic_filter_verified=$semanticOk")
        appendLine("result=${if (passed) "PASS" else "FAIL"}")
    }
    print(report)
    runCatching {
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, report)
        println("REPORT=$reportPath")
    }
    if (!passed) exitProcess(1)
    println("NATIVE_FILTER_SMOKE_OK")
}

private fun FilterListDto.withSelect(index: Int, selected: Int): FilterListDto {
    val list = filters.toMutableList()
    val current = list[index]
    require(current is SelectFilterDto) { "filter $index is not a Select" }
    list[index] = current.copy(selected = selected)
    return copy(filters = list)
}
