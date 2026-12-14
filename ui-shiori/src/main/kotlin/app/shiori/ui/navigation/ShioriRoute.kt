package app.shiori.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.shiori.ui.model.BrowseOrder

/**
 * Navigation model mirroring the upstream Voyager graph for the four M1 screens.
 *
 * Upstream hierarchy (Komikku :app):
 *   main tabs (library / updates / history / browse / more)
 *     -> browse -> SourcesScreen -> BrowseSourceScreen(source) -> MangaScreen(manga) -> reader
 *     -> global search -> MangaScreen
 *
 * Shiori M1 keeps the same levels and back semantics with an explicit back stack instead of
 * Voyager, because Voyager's `rememberScreenModel` needs Injekt/Android glue (ADR-0001 D4).
 */
sealed interface ShioriRoute {
    val key: String

    data object Library : ShioriRoute {
        override val key: String get() = "library"
    }

    data object Updates : ShioriRoute {
        override val key: String get() = "updates"
    }

    /** T26: 更新失败列表 (upstream `LibraryUpdateErrorScreen`), entered from the Updates tab. */
    data object LibraryUpdateErrors : ShioriRoute {
        override val key: String get() = "updates/errors"
    }

    data object History : ShioriRoute {
        override val key: String get() = "history"
    }

    data object Browse : ShioriRoute {
        override val key: String get() = "browse"
    }

    /** "More" is a shell: settings/categories/statistics/downloads are placeholders (T10). */
    data object More : ShioriRoute {
        override val key: String get() = "more"
    }

    // --- T15: local settings -----------------------------------------------------------
    data object Settings : ShioriRoute {
        override val key: String get() = "settings"
    }

    data object SettingsAppearance : ShioriRoute {
        override val key: String get() = "settings/appearance"
    }

    data object SettingsReader : ShioriRoute {
        override val key: String get() = "settings/reader"
    }

    data object SettingsLibrary : ShioriRoute {
        override val key: String get() = "settings/library"
    }

    data object SettingsDownloads : ShioriRoute {
        override val key: String get() = "settings/downloads"
    }

    // --- T36: the categories upstream has and the narrow-window layout needs routes for ------
    /** 进度记录 — honest limitation page (no progress-sync server on desktop). */
    data object SettingsProgress : ShioriRoute {
        override val key: String get() = "settings/progress"
    }

    /** 浏览 — extension manager + the global-search fan-out setting. */
    data object SettingsBrowse : ShioriRoute {
        override val key: String get() = "settings/browse"
    }

    /**
     * 隐私 — honest app-lock explanation + the real 无痕模式 switch.
     *
     * 数据与存储 reuses [DataAndStorage] (the same page the More hub opens); only the entry point
     * differs, so there is one route and one page.
     */
    data object SettingsPrivacy : ShioriRoute {
        override val key: String get() = "settings/privacy"
    }

    /**
     * T36: one extension's own preference page (设置 → 浏览 → 扩展 → 设置). Routed as a full page so
     * the extension list is never nested inside another scrolling settings pane.
     */
    data class ExtensionSettings(val sourceId: String, val sourceName: String) : ShioriRoute {
        override val key: String get() = "settings/extension/$sourceId"
    }


    data object SettingsAdvanced : ShioriRoute {
        override val key: String get() = "settings/advanced"
    }

    /** T30: 设置 → 高级 → 扩展诊断 (load failures, duplicates, extension directory). */
    data object SettingsExtensionDiagnostics : ShioriRoute {
        override val key: String get() = "settings/advanced/extension-diagnostics"
    }

    data object About : ShioriRoute {
        override val key: String get() = "about"
    }

    /** T16: statistics under the More shell (upstream: More -> Statistics). */
    data object Statistics : ShioriRoute {
        override val key: String get() = "statistics"
    }

    /** T17: download queue under the More shell (upstream: More -> Downloads). */
    data object Downloads : ShioriRoute {
        override val key: String get() = "downloads"
    }

    /** T14: category management (upstream: More -> Categories). */
    data object Categories : ShioriRoute {
        override val key: String get() = "categories"
    }

    /** T35: 数据与存储 (upstream: More -> Settings(DataAndStorage)). */
    data object DataAndStorage : ShioriRoute {
        override val key: String get() = "more/data-and-storage"
    }

    /** T35: 批量导入 (upstream SY: More -> BatchAdd). Honest placeholder page. */
    data object BatchImport : ShioriRoute {
        override val key: String get() = "more/batch-import"
    }

    /** T14: one category's manga (members + the rest of the shelf, bulk add/remove). */
    data class CategoryDetail(val categoryId: Long, val categoryName: String) : ShioriRoute {
        override val key: String get() = "category/$categoryId"
    }

    /** T14: shelf sort tags (upstream: category screen -> sort tags). */
    data object SortTags : ShioriRoute {
        override val key: String get() = "sort-tags"
    }

    /** T14: shelf grouped by extension source (upstream `SourceCategoryScreen`). */
    data object SourceCategories : ShioriRoute {
        override val key: String get() = "source-categories"
    }

    data class SourceBrowse(
        val sourceId: String,
        val order: BrowseOrder = BrowseOrder.POPULAR,
    ) : ShioriRoute {
        override val key: String get() = "source/$sourceId/${order.name}"
    }

    /** [sourceId] == null means global search across every installed source. */
    data class Search(val sourceId: String? = null) : ShioriRoute {
        override val key: String get() = "search/${sourceId ?: "all"}"
    }

    data class Manga(val sourceId: String, val mangaUrl: String) : ShioriRoute {
        override val key: String get() = "manga/$sourceId/$mangaUrl"
    }

    /**
     * The reader (T5). Identified by the chapter only: the page position is restored from the
     * progress store, so back/forward and app restarts land on the same page.
     */
    data class Reader(
        val sourceId: String,
        val mangaUrl: String,
        val chapterUrl: String,
    ) : ShioriRoute {
        override val key: String get() = "reader/$sourceId/$mangaUrl/$chapterUrl"
    }
}

/**
 * The five destinations that live in the side rail — the same set and order as upstream
 * Komikku's bottom navigation (library / updates / history / browse / more).
 *
 * About is no longer a top-level destination: it is reachable from the More shell, which keeps
 * the rail at the upstream five tabs.
 */
enum class TopLevelDestination(val route: ShioriRoute) {
    LIBRARY(ShioriRoute.Library),
    UPDATES(ShioriRoute.Updates),
    HISTORY(ShioriRoute.History),
    BROWSE(ShioriRoute.Browse),
    MORE(ShioriRoute.More);

    val key: String get() = route.key
}

class ShioriNavigator(initial: ShioriRoute = ShioriRoute.Library) {
    var backStack: List<ShioriRoute> by mutableStateOf(listOf(initial))
        private set

    val current: ShioriRoute get() = backStack.last()

    val canGoBack: Boolean get() = backStack.size > 1

    /** Top-level tab that owns the current screen (keeps the rail highlighted while drilling in). */
    val topLevel: TopLevelDestination get() = when (backStack.first()) {
        ShioriRoute.Library -> TopLevelDestination.LIBRARY
        ShioriRoute.Updates,
        ShioriRoute.LibraryUpdateErrors,
        -> TopLevelDestination.UPDATES
        ShioriRoute.History -> TopLevelDestination.HISTORY
        ShioriRoute.Browse,
        is ShioriRoute.SourceBrowse,
        is ShioriRoute.Search,
        -> TopLevelDestination.BROWSE
        ShioriRoute.More,
        ShioriRoute.About,
        ShioriRoute.Statistics,
        ShioriRoute.Downloads,
        // T35
        ShioriRoute.DataAndStorage,
        ShioriRoute.BatchImport,
        // T14
        ShioriRoute.Categories,
        is ShioriRoute.CategoryDetail,
        ShioriRoute.SortTags,
        ShioriRoute.SourceCategories,
        // T36: settings categories pushed from the narrow-window list.
        ShioriRoute.SettingsProgress,
        ShioriRoute.SettingsBrowse,
        ShioriRoute.SettingsPrivacy,
        is ShioriRoute.ExtensionSettings,
        -> TopLevelDestination.MORE
        else -> TopLevelDestination.LIBRARY
    }

    fun push(route: ShioriRoute) {
        if (current.key == route.key) return
        backStack = backStack + route
    }

    /** Replace the top of the stack (e.g. switching sort order without growing the stack). */
    fun replaceCurrent(route: ShioriRoute) {
        if (backStack.isEmpty()) {
            backStack = listOf(route)
        } else {
            backStack = backStack.dropLast(1) + route
        }
    }

    fun pop(): Boolean {
        if (!canGoBack) return false
        backStack = backStack.dropLast(1)
        return true
    }

    /** Switch a top-level tab: replaces the whole stack (tabs do not stack). */
    fun selectTopLevel(destination: TopLevelDestination) {
        backStack = listOf(destination.route)
    }
}

