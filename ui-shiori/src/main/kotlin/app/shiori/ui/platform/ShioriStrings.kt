package app.shiori.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import app.shiori.ui.settings.SettingsKeys

/**
 * ADR-0001 D6 — `LocalContext` replacement #2 (upstream: moko-resources `stringResource`,
 * which needs a Context to reach Android resources).
 *
 * Every user-visible string the app needs goes through this facade. M1 ships Chinese defaults;
 * once the i18n decision (ADR-0001 R1) lands, this interface is implemented over that resource
 * system and the screens keep calling the same properties.
 */
interface ShioriStrings {
    // Branding — must always read "Shiori", never Komikku/Tachiyomi.
    val appName: String get() = "Shiori"

    // Top-level destinations (upstream order: library / updates / history / browse / more)
    val library: String get() = "书架"
    val updates: String get() = "更新"
    val history: String get() = "历史"
    val browse: String get() = "浏览"
    val more: String get() = "更多"
    val about: String get() = "关于"

    // Library screen
    val libraryCount: (Int) -> String get() = { "$it 部作品" }
    val libraryEmpty: String get() = "书架是空的"
    val libraryEmptyHint: String get() = "去「浏览」里挑一个源，找到喜欢的作品后加入书架"
    val goBrowse: String get() = "去浏览"
    val viewGrid: String get() = "网格视图"
    val viewList: String get() = "列表视图"

    // Browse screen
    val installedSources: String get() = "已安装扩展的源"
    val globalSearch: String get() = "全局搜索"
    val globalSearchHint: String get() = "在所有已安装的源里搜索关键词"
    val sourceCount: (Int) -> String get() = { "$it 个源" }

    // Source listing / search
    val search: String get() = "搜索"
    val searchPlaceholder: String get() = "搜索标题、作者或标签"
    val searchInSource: (String) -> String get() = { "在「$it」中搜索" }
    val searching: String get() = "正在搜索…"
    val noResults: String get() = "没有找到匹配的作品"
    val noResultsHint: String get() = "换一个关键词试试，或者清空搜索条件"
    val resultCount: (Int) -> String get() = { "$it 个结果" }
    val sortPopular: String get() = "热门"
    val sortLatest: String get() = "最新"
    val refresh: String get() = "刷新"

    // Common
    val back: String get() = "返回"
    val retry: String get() = "重试"
    val loading: String get() = "加载中…"
    val loadFailed: (String) -> String get() = { "加载失败：$it" }
    val comingSoon: (String) -> String get() = { "$it 将在下一里程碑接入" }

    // Detail
    val chapters: String get() = "章节"
    val chapterCount: (Int) -> String get() = { "章节（$it）" }
    val startReading: String get() = "开始阅读"
    val continueReading: String get() = "继续阅读"
    val addToLibrary: String get() = "加入书架"
    val inLibrary: String get() = "已在书架"
    val chapterList: String get() = "章节列表"
    val description: String get() = "简介"
    val openInSource: String get() = "在源中打开"
    val copyTitle: String get() = "复制标题"
    val author: String get() = "作者"
    val artist: String get() = "作画"
    val status: String get() = "状态"
    val pages: (Int) -> String get() = { "$it 页" }

    // Search / detail extras
    val searchHint: String get() = "输入关键词，自动搜索；回车可立即搜索"
    val addedToLibrary: String get() = "已加入书架"
    val removedFromLibrary: String get() = "已移出书架"
    val copiedTitle: String get() = "标题已复制到剪贴板"
    val demoUrlUnavailable: String get() = "该源没有可用的原始链接（地址不是 http/https）"
    val readingComingSoon: (String) -> String get() = { "阅读器（T5）接入后可打开：$it" }
    val openSourceFailed: (String) -> String get() = { "无法打开链接：$it" }

    // Reader (T5)
    val readerTitle: String get() = "阅读器"
    val readingModeSingle: String get() = "单页"
    val readingModeContinuous: String get() = "长条"
    val readingModeToggle: String get() = "切换阅读模式"
    val readingDirectionLtr: String get() = "从左到右"
    val readingDirectionRtl: String get() = "从右到左"
    val readingDirectionToggle: String get() = "切换阅读方向"

    /** T79: the six upstream reading modes (`ReaderDisplayMode`), settings + reader panel. */
    val readingModeDefault: String get() = "跟随默认"
    val readingModeLtr: String get() = "从左到右"
    val readingModeRtl: String get() = "从右到左"
    val readingModeVertical: String get() = "竖向"
    val readingModeWebtoon: String get() = "长条"
    val readingModeContinuousVertical: String get() = "持续竖向"
    val prevPage: String get() = "上一页"
    val nextPage: String get() = "下一页"
    val prevChapter: String get() = "上一章"
    val nextChapter: String get() = "下一章"
    val chapterEnd: String get() = "本章结束"
    val continueToNextChapter: String get() = "继续阅读下一章"
    val zoomInLabel: String get() = "放大"
    val zoomOutLabel: String get() = "缩小"
    val zoomResetLabel: String get() = "原始大小"
    val readerLoadingPages: String get() = "正在加载页面…"
    val readerNoPages: String get() = "这一章没有可显示的页面"
    val readerNoPagesHint: String get() = "请确认该扩展的页面接口可用（查看浏览页的来源提示）"
    val pageIndicator: (Int, Int) -> String get() = { current, total -> "$current / $total" }
    val readerPageCaption: (Int, Int) -> String get() = { current, total -> "第 $current / $total 页" }
    val readerRestored: (Int) -> String get() = { "已回到上次阅读位置：第 $it 页" }
    val readerKeyHints: String get() =
        "← → 翻页 · ↑ ↓ 翻页/滚动 · +/- 缩放 · F 切换模式 · R 切换方向 · Esc 退出"


    // --- T10: History tab ---------------------------------------------------------------
    val historyTitle: String get() = "最近阅读"
    val historyEmpty: String get() = "还没有阅读记录"
    val historyEmptyHint: String get() = "打开一部漫画并读一章，这里就会出现记录"
    val historyCount: (Int) -> String get() = { "$it 条记录" }
    val historyPagePosition: (Int) -> String get() = { "读到第 $it 页" }
    val historyDeleted: String get() = "已删除阅读记录"
    val historyCleared: String get() = "阅读历史已清空"
    val historyClearFailed: String get() = "清空阅读历史失败"
    val selectedCount: (Int) -> String get() = { "已选择 $it 项" }
    val exitSelection: String get() = "退出多选"
    val selectAll: String get() = "全选"
    val deleteSelected: (Int) -> String get() = { "删除选中的 $it 条" }
    val deleteSelectedConfirm: (Int) -> String get() = { "删除 $it 条阅读记录？阅读进度不受影响。" }
    val clearHistory: String get() = "清空阅读历史"
    val clearHistoryConfirm: String get() = "会清空全部阅读历史（章节阅读进度保留），此操作无法撤销。"
    val delete: String get() = "删除"
    val clear: String get() = "清空"
    val cancel: String get() = "取消"
    val deleteThisEntry: String get() = "删除这条记录"

    // --- T10: Updates tab ---------------------------------------------------------------
    val updatesTitle: String get() = "最近更新"
    val updatesEmpty: String get() = "书架里还没有可显示的更新"
    val updatesEmptyHint: String get() = "把作品加入书架并打开详情刷新章节，或在右上角检查更新"
    val checkUpdates: String get() = "检查更新"
    val checkingUpdates: String get() = "正在检查更新…"
    val updatesCheckResult: (Int, Int, Int) -> String get() = { added, failed, skipped ->
        when {
            failed > 0 || skipped > 0 -> "检查完成：新增 $added 章，失败 $failed 本，跳过 $skipped 本"
            else -> "检查完成：新增 $added 章"
        }
    }
    val updatesCheckFailed: (String) -> String get() = { "检查更新失败：$it" }
    val updatesUnread: (Int) -> String get() = { "$it 章未读" }
    val updatesAllRead: String get() = "已读完"
    val latestUpdate: (String) -> String get() = { "最新：$it" }
    val today: String get() = "今天"
    val yesterday: String get() = "昨天"

    // --- T26: update summary + library update errors ------------------------------------
    val updatesSummaryTitle: String get() = "更新检查完成"
    val updatesSummaryNewChapters: (Int) -> String get() = { "新增 $it 章" }
    val updatesSummaryFailed: (Int) -> String get() = { "失败 $it 本" }
    val updatesSummarySkipped: (Int) -> String get() = { "跳过 $it 本" }
    val updatesSummaryDismiss: String get() = "关闭摘要"
    val updatesSummaryViewErrors: String get() = "查看失败项"
    val updatesErrorsEntry: (Int) -> String get() = { "$it 本漫画更新失败" }
    val updatesErrorsEntryAction: String get() = "查看失败项"

    val updateErrorsTitle: (Int) -> String get() = { "更新失败（$it）" }
    val updateErrorsEmpty: String get() = "没有更新失败记录"
    val updateErrorsEmptyHint: String get() =
        "在「更新」页点右上角检查按钮后，源不可用、网络错误或已从源下架的漫画会出现在这里。"
    val updateErrorsClear: String get() = "清空"
    val updateErrorsDelete: String get() = "删除这条失败记录"
    val updateErrorsCleared: String get() = "已清空更新失败记录"
    val updateErrorsSourceUnknown: (String) -> String get() = { "源 $it" }
    val updateErrorsSourceLine: (String) -> String get() = { "来源：$it" }
    val updateErrorsGroupCount: (Int) -> String get() = { "$it 本" }
    val updateErrorsOpenManga: String get() = "打开漫画详情"
    val updateErrorsMissingUrl: String get() = "该漫画记录已不在书架里，无法打开详情"
    val updateErrorsDate: (String) -> String get() = { "最近检查：$it" }

    // --- T26: onboarding -----------------------------------------------------------------
    val onboardingHeading: String get() = "欢迎使用 Shiori"
    val onboardingSubtitle: String get() = "桌面漫画阅读器 · Compose Desktop 界面 + Komikku 扩展源"
    val onboardingStart: String get() = "开始使用"
    val onboardingSkip: String get() = "跳过"
    val onboardingLanguageTitle: String get() = "界面语言"
    val onboardingLanguageValue: String get() = "简体中文（固定）"
    val onboardingLanguageNote: String get() =
        "多语言尚未接入（i18n 资源方案未定）。本版本界面固定为中文，切换语言不会生效，因此不提供点了没反应的选项。"
    val onboardingDataTitle: String get() = "数据目录"
    val onboardingDataNote: String get() =
        "书架、章节、阅读进度、下载和设置都保存在这里。换电脑时复制这个目录即可带走全部数据。"
    val onboardingOpenDataDir: String get() = "打开数据目录"
    val onboardingExtensionsTitle: String get() = "扩展源"
    val onboardingExtensionsNote: String get() =
        "漫画来自已安装的扩展：在「更多 → 设置 → 扩展」选择 .apk / .jar 安装，安装后无需重启。"
    val onboardingBackupTitle: String get() = "备份与迁移"
    val onboardingBackupNote: String get() =
        "数据目录本身就是完整备份：复制它即可备份/迁移。如果「更多 → 设置」里已提供备份导入，可以从那里恢复；" +
            "没有该入口时请手动复制数据目录，本页不会提供点了不生效的按钮。"
    val onboardingFootnote: String get() = "以上内容随时可以在「更多 → 设置」里查看或重新打开。"

    // --- T26: settings entry to show onboarding again -----------------------------------
    val settingsShowOnboarding: String get() = "重新显示引导"
    val settingsShowOnboardingSummary: String get() = "再次查看首次启动的欢迎页（语言、数据目录、扩展说明）"

    // --- T10: More tab ------------------------------------------------------------------
    val moreTitle: String get() = "更多"
    val moreApplication: String get() = "应用"
    val moreSettings: String get() = "设置"
    val moreCategories: String get() = "分类"
    val moreStatistics: String get() = "统计"
    val moreDownloads: String get() = "下载"
    val moreAbout: String get() = "关于 Shiori"
    val morePlaceholderHint: String get() = "占位入口，后续里程碑填充"
    val moreVersionLine: (String) -> String get() = { "Shiori $it" }

    // --- T35: More hub — the two global switches + the three missing entries -------------
    /** Upstream `label_downloaded_only` / `downloaded_only_summary`. */
    val moreDownloadedOnly: String get() = "仅限已下载内容"
    val moreDownloadedOnlySummary: String get() = "筛选书架里的全部作品"

    /** Upstream `pref_incognito_mode` / `pref_incognito_mode_summary`. */
    val moreIncognitoMode: String get() = "无痕模式"
    val moreIncognitoModeSummary: String get() = "暂停记录阅读历史"

    val moreDownloadQueue: String get() = "下载队列"
    val moreLibraryUpdateErrors: String get() = "库更新错误"
    val moreLibraryUpdateErrorsSummary: String get() = "最近一次库更新失败的漫画"
    val moreDataAndStorage: String get() = "数据与存储"
    val moreBatchImport: String get() = "批量导入"
    val moreBatchImportSummary: String get() = "本期未接入，可手动逐本添加"

    // --- T35: 数据与存储 ------------------------------------------------------------------
    val dataAndStorageTitle: String get() = "数据与存储"
    val dataAndStorageEntrySummary: String get() = "目录与磁盘占用"
    val dataAndStorageDirectories: String get() = "目录"
    val dataAndStorageDownloadDirectory: String get() = "下载目录"
    val dataAndStorageCacheDirectory: String get() = "缓存目录"
    val dataAndStorageUsage: String get() = "磁盘占用"
    val dataAndStorageUsageTotal: String get() = "数据目录总占用"
    val dataAndStorageUsageDownloads: String get() = "其中：下载"
    val dataAndStorageUsageCache: String get() = "其中：缓存"
    val dataAndStorageUsageLogs: String get() = "其中：日志"
    val dataAndStorageUsageComputing: String get() = "正在计算占用…"
    val dataAndStorageUsageFailed: (String) -> String get() = { "无法计算占用：$it" }
    val dataAndStorageUsageUnavailable: String get() = "当前环境读不到真实目录（未接入数据层），因此不显示 0 B 的假数字"
    val dataAndStorageRecalculate: String get() = "重新计算"
    val dataAndStorageUsageHint: String get() =
        "下载 / 缓存 / 日志都在数据目录内，这三项是总占用的一部分，不是额外占用。"
    val dataAndStorageBackup: String get() = "备份与恢复"
    val dataAndStorageOpen: String get() = "打开"

    // --- T38: 备份与恢复（导出 / 预览 / 合并与覆盖导入） -------------------------------------
    val backupExportTitle: String get() = "导出备份"
    val backupExportSummary: String get() = "保存为 zip：书架、分类、历史、阅读进度、用户编辑与偏好"
    val backupImportTitle: String get() = "导入备份"
    val backupImportSummary: String get() = "先预览影响，再选择合并或覆盖"
    val backupIncludesNote: String get() =
        "备份包含：书架漫画及其章节与阅读进度、分类与归属、阅读历史、用户编辑的元数据、偏好设置。"
    val backupExcludesNote: String get() =
        "备份不包含：扩展 jar、已下载的图片、日志、搜索缓存与跟踪数据、下载队列——这些要么可重装/重建，" +
            "要么与这台机器绑定。恢复后源需要重新安装，已下载章节需要重新下载。"
    val backupPlaintextNote: String get() =
        "备份是明文 JSON 的 zip，可直接解压阅读，也因此不要公开分享（里面有标题、URL、备注与偏好值，不含任何凭据）。"
    val backupUnavailableTitle: String get() = "备份 / 恢复（未接入）"
    val backupUnavailableNote: String get() =
        "备份引擎（T25 BackupManager：ZIP 备份、版本校验、合并/覆盖导入）没有接入本页面，" +
            "因此这里不提供备份/恢复按钮，也不会伪装成已可用；接入前请直接复制数据目录完成备份。"

    val backupBusyExporting: String get() = "正在导出备份…"
    val backupBusyReading: String get() = "正在读取备份文件…"
    val backupBusyImporting: String get() = "正在导入备份…（不要关闭应用）"
    val backupBusyPreviewing: String get() = "正在计算导入影响…"

    val backupExportDoneTitle: (String) -> String get() = { "已导出 $it" }
    val backupExportDoneDetail: (String, String) -> String get() = { size, counts -> "大小 $size · $counts" }
    val backupCountsSummary: (app.shiori.ui.data.BackupCounts) -> String get() = { counts ->
        buildList {
            add("${counts.mangas} 本漫画")
            add("${counts.chapters} 个章节")
            add("${counts.categories} 个分类")
            add("${counts.history} 条历史")
            add("${counts.metadataEdits} 处用户编辑")
            add("${counts.preferences} 项偏好")
        }.joinToString(" · ")
    }
    val backupImportDoneTitle: (String) -> String get() = { "导入完成（$it）" }
    val backupImportDoneDetail: (String, Long) -> String get() = { impact, millis ->
        "$impact · 用时 $millis ms。书架已重新载入，其他页面在重新进入时刷新。"
    }

    val backupErrorSchemaVersion: (Int, Int) -> String get() = { found, supported ->
        "备份来自 v$found，当前为 v$supported。版本不匹配的备份会被明确拒绝，不做任何猜测性转换；" +
            "请使用与备份文件相匹配的 Shiori 版本，或导出新的备份。"
    }
    val backupErrorCorrupt: (String) -> String get() = { "备份文件无法读取：$it" }
    val backupErrorApply: (String) -> String get() = { "导入失败：$it" }
    val backupErrorBusy: (String) -> String get() = { "无法开始：$it" }
    val backupErrorUnknown: (String) -> String get() = { "备份操作失败：$it" }

    val backupModeMerge: String get() = "合并"
    val backupModeOverwrite: String get() = "覆盖"
    val backupModeMergeHint: String get() = "保留现有数据，只补齐缺失的漫画、章节、分类、历史与偏好"
    val backupModeOverwriteHint: String get() = "清空后导入：现有数据被备份内容替换（需二次确认）"
    fun backupModeLabel(mode: app.shiori.ui.data.BackupMode): String = when (mode) {
        app.shiori.ui.data.BackupMode.MERGE -> backupModeMerge
        app.shiori.ui.data.BackupMode.OVERWRITE -> backupModeOverwrite
    }

    val backupPreviewTitle: (String) -> String get() = { "导入备份：$it" }
    val backupPreviewSource: (app.shiori.ui.data.BackupInfoView) -> String get() = { info ->
        "备份格式 v${info.schemaVersion} · 应用 ${info.appVersion} · 导出时间 ${info.createdAtIso}"
    }
    val backupPreviewMangas: (app.shiori.ui.data.BackupImpact) -> String get() = { impact ->
        "将新增 ${impact.added} 本 / 覆盖 ${impact.overwritten} 本 / 保留 ${impact.kept} 本"
    }
    val backupPreviewChapters: (app.shiori.ui.data.BackupImpact) -> String get() = { impact ->
        "章节：新增 ${impact.added} / 覆盖 ${impact.overwritten} / 保留 ${impact.kept}"
    }
    val backupPreviewCategories: (app.shiori.ui.data.BackupImpact) -> String get() = { impact ->
        "分类：新增 ${impact.added} / 覆盖 ${impact.overwritten} / 保留 ${impact.kept}"
    }
    val backupPreviewHistory: (app.shiori.ui.data.BackupImpact) -> String get() = { impact ->
        "历史：新增 ${impact.added} / 覆盖 ${impact.overwritten} / 保留 ${impact.kept}"
    }
    val backupPreviewPreferences: (app.shiori.ui.data.BackupImpact) -> String get() = { impact ->
        "偏好：新增 ${impact.added} / 覆盖 ${impact.overwritten} / 保留 ${impact.kept}"
    }
    val backupPreviewModeLabel: String get() = "导入模式"
    val backupPreviewConfirmMerge: String get() = "开始导入"
    val backupPreviewConfirmOverwrite: String get() = "覆盖导入…"
    val backupPreviewCancel: String get() = "取消"
    val backupPreviewComputing: String get() = "正在计算影响…"
    val backupPreviewNothingToWrite: String get() = "备份内容已全部存在，这个模式不会写入任何数据。"

    val backupOverwriteTitle: String get() = "确认覆盖导入"
    val backupOverwriteBody: (app.shiori.ui.data.BackupImpactView) -> String get() = { impact ->
        "当前数据将被替换：现有 ${impact.mangas.overwritten} 本漫画、${impact.chapters.overwritten} 个章节、" +
            "${impact.categories.overwritten} 个分类会被清空，然后写入备份内容。" +
            "此操作无法撤销（备份文件本身不会被修改）。"
    }
    val backupOverwriteConfirm: String get() = "确认覆盖"
    val backupOverwriteCancel: String get() = "取消"
    val backupOverwriteNeedsConfirmation: String get() = "覆盖导入需要再次确认"

    // --- T35: 批量导入 --------------------------------------------------------------------
    val batchImportTitle: String get() = "批量导入"
    val batchImportHeading: String get() = "从 URL 批量导入书架"
    val batchImportStatus: String get() = "本期未接入"
    val batchImportSummaryLine: String get() = "原版是粘贴一批 URL 一次性加入书架，Shiori 还没有这条管线"
    val batchImportExplanation: String get() =
        "原版（Komikku/SY）支持粘贴一批漫画页面 URL，一次性加入书架。Shiori 本版本没有接入这条管线：" +
            "扩展宿主只提供浏览、搜索与章节读取，没有可用的批量导入接口。"
    val batchImportManualTitle: String get() = "现在可以这样做"
    val batchImportManualSteps: List<String> get() = listOf(
        "在「浏览」里选择扩展源，搜索或翻列表找到作品",
        "进入漫画详情页，点「加入书架」",
        "重复以上两步，逐本添加",
    )
    val batchImportNotFake: String get() =
        "这里不会出现一个点了没反应的输入框或「导入」按钮。批量导入接入后会替换本页内容。"

    // --- T16: statistics screen ---------------------------------------------------------
    val statisticsTitle: String get() = "统计"
    val statisticsEntryHint: String get() = "书架与阅读统计"
    val statisticsLibrary: String get() = "书架"
    val statisticsTitles: String get() = "书架漫画"
    val statisticsChapters: String get() = "章节总数"
    val statisticsReadChapters: String get() = "已读章节"
    val statisticsUnreadChapters: String get() = "未读章节"
    val statisticsBookmarks: String get() = "收藏章节"
    val statisticsHistory: String get() = "历史条数"
    val statisticsReadDuration: String get() = "累计阅读时长"
    val statisticsBySource: String get() = "按来源"
    val statisticsByCategory: String get() = "按分类"
    val statisticsEmpty: String get() = "还没有可统计的数据"
    val statisticsEmptyHint: String get() = "把作品加入书架、读几章之后，这里会显示书架与阅读的统计"
    val statisticsLoadFailed: (String) -> String get() = { "统计加载失败：$it" }
    val statisticsNoDistribution: String get() = "暂无数据"
    val statisticsUnknownSource: (String) -> String get() = { "未知来源 ${it.take(8)}" }
    val statisticsUncategorized: String get() = "未分类"
    val statisticsDurationNone: String get() = "0 分钟"
    val statisticsDurationLessThanMinute: String get() = "不到 1 分钟"
    val statisticsDurationMinutes: (Long) -> String get() = { "$it 分钟" }
    val statisticsDurationHours: (Long) -> String get() = { "$it 小时" }
    val statisticsDurationHoursMinutes: (Long, Long) -> String get() = { hours, minutes ->
        "$hours 小时 $minutes 分钟"
    }

    // --- T15: Settings -------------------------------------------------------------------
    val settings: String get() = "设置"
    val settingsAppearance: String get() = "外观"
    val settingsReader: String get() = "阅读器"
    val settingsLibrary: String get() = "书架"
    val settingsDownloads: String get() = "下载"
    val settingsAdvanced: String get() = "高级"
    val settingsAbout: String get() = "关于"
    val settingsAppearanceSummary: String get() = "主题、主题预设、纯黑模式、漫画信息"
    val settingsReaderSummary: String get() = "默认阅读模式、方向、缩放上限、点击翻页区域"
    val settingsLibrarySummary: String get() = "网格列数、未读角标、默认分类"
    val settingsDownloadsSummary: String get() = "下载目录、并发数"
    val settingsAdvancedSummary: String get() = "数据/日志目录、清空历史与缓存、版本信息"
    val settingsAboutSummary: String get() = "版本、上游基准、组件来源"
    val settingsBack: String get() = "返回设置"

    // --- T36: the four categories upstream has and T15 did not --------------------------
    val settingsProgress: String get() = "进度记录"
    val settingsProgressSummary: String get() = "阅读进度同步、本地备份"
    val settingsBrowse: String get() = "浏览"
    val settingsBrowseSummary: String get() = "扩展源、全局搜索"
    val settingsDataAndStorage: String get() = "数据与存储"
    val settingsDataAndStorageSummary: String get() = "目录、磁盘占用、备份"
    val settingsPrivacy: String get() = "隐私"
    val settingsPrivacySummary: String get() = "应用锁、无痕模式"

    // 进度记录 (honest limitation page — no switches at all)
    val progressUpstreamTitle: String get() = "原版这块是「阅读进度同步」"
    val progressUpstreamBody: String get() =
        "Android 版可以登录账号，把每章读到第几页上传到服务端，再在另一台设备上下载回来。" +
            "它依赖一个账号体系和一个始终在线的服务端。"
    val progressDesktopTitle: String get() = "桌面版为什么不做「上传 / 下载到本地备份文件」"
    val progressDesktopBody: String get() =
        "把进度写进一个本地文件不是同步：文件还在同一台机器上，换设备要手动拷贝，冲突时也没有" +
            "「哪份更新」的判定规则。做成一个按钮只会让人以为进度已经在多台设备间一致，而这个承诺" +
            "我们兑现不了。真正的同步需要一个账号服务，本期没有。"
    val progressExistingTitle: String get() = "现在有的替代品"
    val progressExistingBody: String get() =
        "· 阅读进度本身已经落库：每章的页码与已读状态存在本地数据库里，重启、重开章节都保留；\n" +
            "· 无痕模式（设置 → 隐私）可以暂停记录阅读历史；\n" +
            "· 数据与存储页有目录与占用，备份 / 恢复引擎已实现但界面尚未接入，接入后是「整库打包」，" +
            "不是细粒度进度同步。"
    val progressNoSwitchNote: String get() =
        "因此这一页没有开关：没有服务端可同步，也没有可靠的跨设备通道，放一个「立即同步」按钮就是假控件。"

    // 浏览 (extension management promoted here + the global-search setting)
    val browseSourcesSection: String get() = "扩展与图源"
    val browseSourcesHint: String get() =
        "安装、升级、卸载扩展（.apk / .jar），扩展宿主进程内完成，无需重启。扩展提供的源会立即出现在浏览页。"
    val browseGlobalSearchSection: String get() = "全局搜索"
    val searchConcurrency: String get() = "同时搜索的源数量"
    val searchConcurrencySummary: String get() = "全局搜索时最多同时查询多少个源；改完立即生效"
    val searchConcurrencyHint: String get() =
        "范围 ${SettingsKeys.MIN_SEARCH_CONCURRENCY}–${SettingsKeys.MAX_SEARCH_CONCURRENCY}：" +
            "调小更省流量、对弱网更友好；调大能更早看到结果。单个源仍然串行，上限受扩展宿主与网络限制。"
    val browseGlobalSearchNote: String get() =
        "搜索本身按输入停顿 300ms 后自动发起，回车立即发起；结果按源分组显示。"

    // 隐私 (honest app-lock explanation + the real incognito switch)
    val privacySecuritySection: String get() = "安全"
    val privacyRecordsSection: String get() = "阅读记录"
    val privacyAppLockTitle: String get() = "应用锁"
    val privacyAppLockSummary: String get() = "启动时需要输入密码（本版本未提供）"
    val privacyAppLockBody: String get() =
        "桌面版没有做应用锁。原因不是懒得做，而是做了也不成立：进程和数据库都跑在你自己的用户" +
            "账户下，同一账户里的任何程序都能直接读数据目录里的文件；一个只在启动时拦一道的密码框" +
            "挡不住这些，却会让人以为数据被加密了。做不到真正保护就不放这个锁。" +
            "需要保护数据时，请用系统账户锁、整盘加密，或把数据目录放在受控位置。"
    val privacyIncognitoSection: String get() = "无痕模式"
    val privacyIncognitoBody: String get() =
        "打开后阅读器不写任何阅读记录：不写章节的已读标记、不写读到第几页、也不写历史。" +
            "会话内的位置仍在内存里；关掉开关后恢复记录。"
    val privacyIncognitoNoHistoryNote: String get() =
        "「清空阅读历史」在设置 → 高级；它只删历史记录，章节阅读进度保留。"

    // Appearance (T37: theme presets replace T15's accent-only presets)
    val themeMode: String get() = "主题"
    val themeModeSystem: String get() = "跟随系统"
    val themeModeLight: String get() = "浅色"
    val themeModeDark: String get() = "深色"

    val themePresetSection: String get() = "主题预设"
    val themePresetSelected: String get() = "已选中"
    val themePresetDefault: String get() = "默认"
    val themePresetDynamic: String get() = "动态"
    val themePresetCustom: String get() = "自定义"
    val themePresetCottonCandy: String get() = "棉花糖"
    val themePresetMocha: String get() = "摩卡"
    val themePresetCatppuccin: String get() = "Catppuccin"
    val themePresetGreenApple: String get() = "青苹果"
    val themePresetLavender: String get() = "薰衣草"
    val themePresetDynamicHint: String get() =
        "动态：以 Windows 系统强调色作为种子色，生成整套配色；系统强调色变化后重开应用生效。"
    val themePresetDynamicFallback: String get() =
        "动态：当前系统没有报告强调色，配色回退到「默认」。可以在 Windows 设置 → 个性化 → 颜色 里指定强调色。"

    val themeCustomPrimary: String get() = "自定义主色"
    val themeCustomHue: String get() = "色相"
    val themeCustomSaturation: String get() = "饱和度"
    val themeCustomLightness: String get() = "亮度"

    val amoledDark: String get() = "纯黑深色模式"
    val amoledDarkSummary: String get() = "深色主题下把背景与表面压到纯黑（#000000），适合 OLED 屏幕"
    val amoledDarkDisabled: String get() = "浅色主题下没有可压黑的背景，先切换到深色（或跟随系统且系统为深色）"

    val mangaInfoSection: String get() = "漫画信息"
    val coverBasedTheme: String get() = "基于封面的主题"
    val coverBasedThemeStyle: String get() = "基于封面的主题样式"
    val coverBasedThemeStyleValue: String get() = "鲜艳 / 柔和"
    val coverBasedThemeUnavailable: String get() =
        "本版本未提供：做法是从封面图提取主色，再让详情页的整套配色跟随它变化。桌面端的封面是异步加载的，" +
            "主题在导航之上，需要新增一条「封面主色 → 主题」的回传链路，相当于把主题系统再做一遍；" +
            "本期先把 8 个主题预设做扎实，不放一个点了没效果的开关。"
    val coverBasedThemeStyleUnavailable: String get() =
        "随「基于封面的主题」一起暂不提供（鲜艳 / 柔和是封面主色的两种调色风格）。"
    val notProvided: String get() = "本版本未提供"
    val panoramaCover: String get() = "全景封面"
    val panoramaCoverSummary: String get() =
        "详情页的封面改为通栏 3:2 横幅（书架松散网格同步使用全景比例）；关掉是 2:3 书封裁切"

    val language: String get() = "界面语言"
    val languageUnavailable: String get() = "暂不可用：i18n 资源方案未定（ADR-0001 R1），当前固定中文"
    val languageValue: String get() = "简体中文（固定）"

    // Reader
    val defaultReaderMode: String get() = "默认阅读模式"
    val defaultReaderDirection: String get() = "阅读方向"
    val readerMaxZoom: String get() = "缩放上限"
    val readerZoomOption: (Int) -> String get() = { "${it}x" }
    val readerTapZone: String get() = "点击翻页区域"
    val tapZoneThirds: String get() = "三分区（左右翻页，中间呼出菜单）"
    val tapZoneHalves: String get() = "左右两半"
    val tapZoneDisabled: String get() = "禁用点击翻页（仅键盘/HUD）"
    val readerSettingsAppliedOnOpen: String get() = "阅读器打开章节时生效；在阅读器内切换会写回同一份设置"
    val readerBrightnessNote: String get() = "亮度：桌面端由系统/显示器控制，不提供应用内亮度调节"

    // Library
    val libraryGridColumns: String get() = "网格列数"
    val libraryColumnsAdaptive: String get() = "自适应"
    val libraryColumnsOption: (Int) -> String get() = { "$it 列" }
    val libraryShowUnreadBadges: String get() = "显示未读角标"
    val libraryShowUnreadBadgesSummary: String get() = "书架网格/列表上的未读章节数"

    // --- T33: library filter/sort panel ------------------------------------------------
    val libraryFilterSort: String get() = "筛选 / 排序"
    val libraryPanelTitle: String get() = "书架设置"
    val libraryPanelClose: String get() = "关闭面板"
    val libraryTabFilter: String get() = "筛选"
    val libraryTabSort: String get() = "排序"
    val libraryTabDisplay: String get() = "显示"
    val libraryTabGroup: String get() = "分组"

    val librarySortTitle: String get() = "标题"
    val librarySortLastUpdate: String get() = "最近更新"
    val librarySortDateAdded: String get() = "最近入库"
    val librarySortUnreadCount: String get() = "未读数量"
    val librarySortTotalChapters: String get() = "章节数"
    val librarySortTrackerScore: String get() = "追踪分数"
    val librarySortAscending: String get() = "正序"
    val librarySortDescending: String get() = "倒序"
    val librarySortHint: String get() = "再次点击已选中的维度可以切换正序 / 倒序"

    val libraryDisplayMode: String get() = "显示模式"
    val libraryModeCompactGrid: String get() = "紧凑网格"
    val libraryModeComfortableGrid: String get() = "松散网格"
    val libraryModeList: String get() = "列表"
    val libraryModeCoverOnlyGrid: String get() = "封面网格"
    val libraryModeComfortableGridPanorama: String get() = "全景松散网格"
    val libraryColumnsPerRow: String get() = "每行数目"
    val libraryColumnsAuto: String get() = "自适应"
    val libraryColumnsValue: (Int) -> String get() = { "$it" }
    val libraryColumnsHint: String get() = "仅网格模式可调；自适应会按窗口宽度决定列数"

    val libraryFilterPlaceholder: String get() =
        "筛选尚未接入：本面板还不是筛选器。（全局的「仅限已下载内容」在「更多」页，由数据层过滤书架。）" +
            "未读 / 已读筛选会在后续任务补齐。"
    val libraryGroupPlaceholder: String get() =
        "分组尚未接入：当前版本把书架作为单一网格显示，按来源 / 状态分组会在后续任务补齐。"

    // --- T34: shelf card markers (显示 tab groups) -------------------------------------
    val libraryMarkersHeading: String get() = "标记和按钮"
    val libraryTagsHeading: String get() = "标签"
    val libraryDownloadBadge: String get() = "已下载的章节数"
    val libraryUnreadBadge: String get() = "未读章节"
    val libraryLocalBadge: String get() = "本地源"
    val libraryLanguageBadge: String get() = "语言"
    val libraryLanguageIcon: String get() = "使用语言图标"
    val librarySourceBadge: String get() = "源图标"
    val libraryContinueReadingButton: String get() = "继续阅读按钮"
    val libraryCategoryLabels: String get() = "显示分类标签"
    val libraryMarkersHint: String get() =
        "每一项只在该作品有对应数据时出现（无已下载章节就不显示下载角标，源没有语言码就不显示语言）。"
    val libraryCompactDegradeHint: String get() =
        "窄窗口下：语言改为文字码，分类标签只显示第一个，本地标识显示为「本」，源图标与继续阅读按钮缩小。"

    val libraryNoNextChapter: String get() = "没有下一章可读"

    val librarySelectAllUnavailable: String get() = "书架多选尚未接入"
    val libraryRefreshShelf: String get() = "刷新书架"
    val libraryRefreshed: String get() = "书架已刷新"
    // T21: default category is a real control now (new shelf entries join it automatically).
    val settingsDefaultCategory: String get() = "默认分类"
    val settingsDefaultCategorySummary: String get() = "新加入书架的漫画会自动归入该分类"
    val settingsDefaultCategoryNone: String get() = "不自动分类"

    // Downloads
    val downloadConcurrency: String get() = "同时下载章节数"
    val downloadConcurrencySummary: String get() = "对 DownloadEngine.setConcurrency 立即生效"
    val downloadDirectory: String get() = "下载目录"
    val changeDownloadDirectory: String get() = "更改…"
    val openDownloadDirectory: String get() = "打开文件夹"
    val downloadDirectoryRestartNote: String get() = "下载目录在下次启动时生效（下载引擎启停期间不迁移已有文件）"
    val downloadNetworkNote: String get() = "桌面端没有移动网络计费概念；当前也没有自动下载触发点，只有手动加入队列才会下载（等价于上游「仅 Wi-Fi」的语义说明，因此不提供该开关）"

    // Advanced
    val dataDirectoryTitle: String get() = "数据目录"
    val logDirectoryTitle: String get() = "日志目录"
    val openLogDirectory: String get() = "打开日志目录"
    val versionTitle: String get() = "版本"
    val upstreamShaTitle: String get() = "上游基准"
    val copyUpstreamSha: String get() = "复制 SHA"
    val clearHistoryTitle: String get() = "清空阅读历史"
    val clearHistorySummary: String get() = "删除全部历史记录（章节阅读进度保留）"
    val clearHistoryDone: String get() = "阅读历史已清空"
    val clearCacheTitle: String get() = "清空缓存"
    val clearCacheSummary: String get() = "删除封面/页面缓存文件"
    val clearCacheDone: (String) -> String get() = { "已清理 $it" }
    val clearCacheFailed: String get() = "清理缓存失败"
    val bytesFreed: (Long) -> String get() = {
        when {
            it >= 1024L * 1024L -> "%.1f MB".format(it / (1024f * 1024f))
            it >= 1024L -> "%.1f KB".format(it / 1024f)
            else -> "$it B"
        }
    }
    val settingsUnavailable: (String) -> String get() = { "$it（未实现）" }
    val chooseDirectoryTitle: String get() = "选择目录"
    val settingsCopied: String get() = "已复制"

    // About
    val aboutTitle: String get() = "关于 Shiori"
    val aboutTagline: String get() = "桌面漫画阅读器 · 基于 Komikku 界面组件"
    val version: String get() = "版本"
    val upstreamBase: String get() = "上游基准"
    val dataDirectory: String get() = "数据目录"
    val openDataDirectory: String get() = "打开数据目录"
    val buildInfoSection: String get() = "构建信息"
    val componentProvenance: String get() = "组件来源"
    val componentProvenanceBody: String get() =
        "界面组件来自 Komikku presentation-core，逐字/适配移植清单见 ui-komikku/PORT_MANIFEST.md。"
    val dataSourceNotice: String get() =
        "数据来自已安装的扩展源（轻量扩展宿主）；书架、章节与阅读进度保存在本地数据库，重启后保留。"

    // --- T17: download queue --------------------------------------------------------------
    val downloadQueueTitle: String get() = "下载队列"
    val downloadQueueEntryHint: String get() = "队列进度、已下载章节与磁盘占用"
    val downloadQueueEmpty: String get() = "下载队列是空的"
    val downloadQueueEmptyHint: String get() = "在漫画详情的章节列表里点下载按钮，章节会出现在这里"
    val downloadPause: String get() = "暂停全部"
    val downloadResume: String get() = "恢复下载"
    val downloadCancel: String get() = "取消"
    val downloadRetry: String get() = "重试"
    val downloadRemove: String get() = "移除"
    val downloadCancelAll: String get() = "取消全部"
    val downloadClearCompleted: String get() = "移除已完成"
    val downloadQueueSummary: (Int, Int) -> String get() = { completed, total -> "已完成 $completed / $total" }
    val downloadQueueActive: (Int) -> String get() = { "进行中 $it" }
    val downloadQueueErrors: (Int) -> String get() = { "失败 $it" }
    val downloadConcurrencyValue: (Int) -> String get() = { "并发 $it" }
    val downloadQueuePages: (Int, Int) -> String get() = { done, total -> "$done / $total 页" }
    val downloadStateQueuing: String get() = "排队中"
    val downloadStateDownloading: String get() = "下载中"
    val downloadStateCompleted: String get() = "已完成"
    val downloadStateError: String get() = "失败"
    val downloadStateCanceled: String get() = "已取消"
    val downloadErrorNetwork: String get() = "网络错误"
    val downloadErrorSource: String get() = "扩展源不可用"
    val downloadErrorStorage: String get() = "写入失败"
    val downloadErrorUnknown: String get() = "未知错误"
    val downloadDownloadedSection: String get() = "已下载"
    val downloadDownloadedCount: (Int) -> String get() = { "$it 章已下载" }
    val downloadDiskUsage: (String) -> String get() = { "磁盘占用 $it" }
    /** T21: one summary line under the "已下载" header — chapters and size belong together, pages not here. */
    val downloadDownloadedSummary: (Int, String) -> String get() = { chapters, bytes -> "$chapters 章 · 磁盘占用 $bytes" }

    /** T21: a downloaded chapter row is about pages (and its size), never "chapters". */
    val downloadChapterPagesSummary: (Int, String) -> String get() = { pages, bytes -> "$pages 页 · $bytes" }
    val downloadGroupSummary: (Int, String) -> String get() = { chapters, bytes -> "$chapters 章 · $bytes" }
    val downloadEnqueueSuccess: String get() = "已加入下载队列"
    val downloadAlreadyDownloaded: String get() = "该章已下载"
    val downloadUnavailable: String get() = "下载不可用（扩展宿主未就绪或章节未在库中）"
    val downloadChapterAction: String get() = "下载这一章"
    val downloadChapterDone: String get() = "已下载"
    val downloadOpenQueue: String get() = "查看下载队列"
    val downloadPaused: String get() = "下载已暂停"
    val downloadResumed: String get() = "下载已恢复"
    val downloadCanceledNotice: String get() = "已取消该章节下载"
    val downloadRemovedNotice: String get() = "已移除该章节的下载"
    val downloadClearedNotice: (Int) -> String get() = { "已移除 $it 个已完成条目" }
    val downloadActionFailed: (String) -> String get() = { "操作失败：$it" }

    // --- T24: manga detail action surface ------------------------------------------------
    val mangaMenu: String get() = "更多操作"
    val editInfo: String get() = "编辑信息"
    val shareLink: String get() = "分享（复制链接）"
    val copiedLink: String get() = "链接已复制到剪贴板"
    val removeFromLibrary: String get() = "从书架移除"

    // Edit dialog
    val editMangaTitle: String get() = "编辑漫画信息"
    val editTitleField: String get() = "标题"
    val editAuthorField: String get() = "作者"
    val editArtistField: String get() = "作画"
    val editCoverField: String get() = "封面地址"
    val editDescriptionField: String get() = "简介"
    val editGenresField: String get() = "标签（用逗号分隔）"
    val editStatusField: String get() = "状态"
    val editSave: String get() = "保存"
    val editCancel: String get() = "取消"
    val editResetSource: String get() = "恢复源数据"
    val editSourceHint: (String) -> String get() = { "来源：$it" }
    val editSourceHintEmpty: String get() = "来源：无"
    val editOverrideNote: String get() =
        "保存后只写本地覆盖值：源提供的标题、作者、简介等原始数据不会被修改，源刷新也不会覆盖你的编辑。"
    val editOverrideCount: (Int) -> String get() = { "$it 项已自定义" }
    val editSaved: String get() = "已保存自定义信息"
    val editResetDone: String get() = "已恢复源数据"

    // Delete dialog (upstream ClearMangaDialog semantics)
    val deleteLibraryTitle: String get() = "从书架移除"
    val deleteLibraryBody: (String) -> String get() = { "《$it》将从书架移除。" }
    val deleteLibraryChapters: (Int) -> String get() = { "同时删除章节记录（$it 章，阅读进度会丢失）" }
    val deleteLibraryDownloads: (Int) -> String get() = { "同时删除已下载文件（$it 章）" }
    val deleteLibraryNoDownloads: String get() = "同时删除已下载文件（当前没有已下载章节）"
    val deleteLibraryConfirm: String get() = "移除"
    val deleteLibraryNote: String get() = "不勾选任何选项时，只清除书架标记：章节与阅读进度仍保留在本地。"

    // Tracking entry — the services are not integrated in this version.
    val tracking: String get() = "跟踪"
    val trackingNotConnected: String get() = "跟踪服务尚未接入"
    val trackingSetUp: String get() = "设置跟踪"
    val trackingDialogTitle: String get() = "跟踪服务尚未接入"
    val trackingDialogBody: String get() =
        "这个版本没有接入任何跟踪服务（MyAnimeList、AniList、Shikimori 等），因此无法登录，也无法同步阅读进度。\n\n" +
            "已读状态、阅读位置都只保存在本地数据库里；接入跟踪服务后，这里会显示登录状态与同步进度。"
    val trackingDialogOk: String get() = "知道了"

    // Chapter sort / filter
    val chapterSort: String get() = "排序"
    val chapterSortBySource: String get() = "来源顺序"
    val chapterSortByNumber: String get() = "章节号"
    val chapterSortByUploaded: String get() = "上传时间"
    val chapterSortByTitle: String get() = "标题"
    val chapterSortDescending: String get() = "倒序"
    val chapterSortAscending: String get() = "正序"
    val chapterFilterAll: String get() = "全部"
    val chapterFilterUnread: String get() = "未读"
    val chapterFilterRead: String get() = "已读"
    val chapterHeaderCount: (Int, Int) -> String get() = { total, shown ->
        if (total == shown) "章节（$total）" else "章节（$shown / $total）"
    }
    val chapterUnreadSummary: (Int) -> String get() = { "$it 章未读" }

    // Batch chapter actions
    val batchSelectedCount: (Int) -> String get() = { "已选择 $it 项" }
    val batchSelectAll: String get() = "全选"
    val batchMarkRead: String get() = "标记已读"
    val batchMarkUnread: String get() = "标记未读"
    val batchDownload: String get() = "下载所选"
    val batchExitSelection: String get() = "退出多选"
    val batchMarkedRead: (Int) -> String get() = { "已把 $it 章标记为已读" }
    val batchMarkedUnread: (Int) -> String get() = { "已把 $it 章标记为未读" }
    val batchMarkFailed: (String) -> String get() = { "批量标记失败：$it" }
    val batchDownloadQueued: (Int) -> String get() = { "已把 $it 章加入下载队列" }
    val batchDownloadNothing: String get() = "所选章节都已下载"
    val batchNothingSelected: String get() = "请先选择章节"
    val detailStoreUnavailable: String get() = "本地数据库不可用，改动没有保存"

    // T22: extension management (install / upgrade / uninstall without restarting)
    val extensions: String get() = "扩展"
    val extensionsSummary: String get() = "安装、升级、卸载扩展（.apk / .jar），即时生效"
    val extensionsInstall: String get() = "安装扩展（.apk / .jar）"
    val extensionsInstallHint: String get() = "选择 Tachiyomi / Komikku 扩展文件；APK 由宿主进程转换，界面进程不加载扩展字节码"
    val extensionsDirectory: (String) -> String get() = { "扩展目录：$it" }
    val extensionsEmpty: String get() = "还没有安装任何扩展"
    val extensionsEmptyHint: String get() = "点上面的按钮选择 .apk 或 .jar 文件"
    val extensionsRefresh: String get() = "刷新"
    val extensionsUninstall: String get() = "卸载"
    val extensionsUninstallConfirm: (String) -> String get() = { "确定卸载扩展 $it 吗？它的源会立即消失（书架里已加入的作品保留）。" }
    val extensionsCancel: String get() = "取消"
    val extensionsInstalling: String get() = "正在安装…"
    val extensionsUninstalling: String get() = "正在卸载…"
    val extensionsLoaded: String get() = "已加载"
    val extensionsLoadFailed: String get() = "加载失败"
    val extensionsSourceCount: (Int) -> String get() = { "$it 个源" }
    val extensionsVersion: (String) -> String get() = { "版本 $it" }
    val extensionsInstallFailed: (String) -> String get() = { "安装失败：$it" }
    val extensionsUninstallFailed: (String) -> String get() = { "卸载失败：$it" }
    val extensionsPickCancelled: String get() = "已取消选择文件"

    // T23: extension-specific settings (PreferenceScreen rendered as data)
    val extensionSettings: String get() = "扩展设置"
    val extensionSettingsLoading: String get() = "正在读取扩展设置…"
    val extensionSettingsEmpty: String get() = "该扩展没有可配置的设置项"
    val extensionSettingsHint: String get() = "设置写入扩展自己的偏好存储，扩展的下一次请求立即使用新值"
    val extensionSettingsSaveFailed: (String) -> String get() = { "保存失败：$it" }
    val extensionSettingsSaved: String get() = "已保存"
    val extensionSettingsEdit: String get() = "编辑"
    val extensionSettingsTextHint: String get() = "输入新值"
    val extensionSettingsSave: String get() = "保存"
    val extensionSettingsCancel: String get() = "取消"
    val extensionSettingsDefault: (String) -> String get() = { "默认：$it" }
    val extensionSettingsDiagnostics: (Int) -> String get() = { "$it 个设置项无法映射，已跳过（详见诊断）" }
}

object ShioriStringsDefault : ShioriStrings

val LocalShioriStrings = staticCompositionLocalOf<ShioriStrings> { ShioriStringsDefault }

