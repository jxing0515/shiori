package app.shiori.desktop.data

import app.shiori.ui.data.SortTagStore
import app.shiori.ui.model.SortTag
import app.shiori.ui.model.SortTagMutation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * T14 sort-tag adapter — same storage as upstream, no new table.
 *
 * Upstream (SY) keeps these in `LibraryPreferences.sortTagsForLibrary()`: a string set whose
 * entries are `"<index>|<name>"`, read back sorted by index. Writing that exact format means the
 * preferences file stays compatible with the rest of the ported code, and reordering is simply
 * rewriting the prefixes.
 */
class SqlSortTagStore(
    data: ShioriDataLayer,
) : SortTagStore {

    private val preference = LibraryPreferences(data.preferences).sortTagsForLibrary()
    private val state = MutableStateFlow<List<SortTag>>(emptyList())

    override val tags: StateFlow<List<SortTag>> = state.asStateFlow()


    override suspend fun refresh() = withContext(Dispatchers.IO) {
        state.value = parse(preference.get()).map { (index, name) -> SortTag(name, index) }
    }

    override suspend fun create(name: String): SortTagMutation = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext SortTagMutation.InvalidName
        val current = parse(preference.get())
        if (current.any { it.second.equals(trimmed, ignoreCase = true) }) {
            return@withContext SortTagMutation.DuplicateName
        }
        val next = current.size
        val updated = current + (next to trimmed)
        runCatching { preference.set(encode(updated)) }
            .onFailure { return@withContext SortTagMutation.Failed(it.message ?: "write failed") }
        state.value = updated.map { (index, name) -> SortTag(name, index) }
        SortTagMutation.Success
    }

    override suspend fun delete(name: String): SortTagMutation = withContext(Dispatchers.IO) {
        val current = parse(preference.get())
        if (current.none { it.second == name }) {
            return@withContext SortTagMutation.Failed("标签不存在")
        }
        val updated = current.filterNot { it.second == name }
        runCatching { preference.set(encode(updated)) }
            .onFailure { return@withContext SortTagMutation.Failed(it.message ?: "write failed") }
        state.value = updated.map { (index, name) -> SortTag(name, index) }
        SortTagMutation.Success
    }

    override suspend fun move(name: String, up: Boolean): SortTagMutation = withContext(Dispatchers.IO) {
        val current = parse(preference.get()).toMutableList()
        val from = current.indexOfFirst { it.second == name }
        if (from < 0) return@withContext SortTagMutation.Failed("标签不存在")
        val to = if (up) from - 1 else from + 1
        if (to !in current.indices) return@withContext SortTagMutation.Success
        current.add(to, current.removeAt(from))
        val updated = current.mapIndexed { index, (_, tagName) -> index to tagName }
        runCatching { preference.set(encode(updated)) }
            .onFailure { return@withContext SortTagMutation.Failed(it.message ?: "write failed") }
        state.value = updated.map { (index, name) -> SortTag(name, index) }
        SortTagMutation.Success
    }

    private fun parse(raw: Set<String>): List<Pair<Int, String>> = raw.mapNotNull { entry ->
        val separator = entry.indexOf('|')
        if (separator <= 0) return@mapNotNull null
        val index = entry.substring(0, separator).toIntOrNull() ?: return@mapNotNull null
        index to entry.substring(separator + 1)
    }.sortedBy { it.first }

    private fun encode(tags: List<Pair<Int, String>>): Set<String> =
        tags.mapIndexed { index, (_, name) -> "$index|$name" }.toSet()

    private fun log(stage: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlSortTagStore",
            "$stage failed: ${error::class.java.simpleName}: ${error.message}",
        )
    }
}
