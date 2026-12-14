package app.shiori.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import app.shiori.ui.platform.LocalShioriStrings

/**
 * T36 — the ten settings categories, in upstream `SettingsMainScreen.items` order:
 * 外观 / 书架 / 阅读器 / 下载 / 进度记录 / 浏览 / 数据与存储 / 隐私 / 高级 / 关于.
 *
 * [key] is the stable slug used for the test tags of the row ([app.shiori.ui.ShioriTestTags
 * .settingsCategoryRow]) and matches the existing `settings-row-*` constants for the seven groups
 * T15 shipped, so no test had to be renamed for those.
 */
enum class SettingsCategory(val key: String) {
    APPEARANCE("appearance"),
    LIBRARY("library"),
    READER("reader"),
    DOWNLOADS("downloads"),
    PROGRESS("progress"),
    BROWSE("browse"),
    DATA_AND_STORAGE("data-and-storage"),
    PRIVACY("privacy"),
    ADVANCED("advanced"),
    ABOUT("about"),
    ;

    /** Leading icon of the category row (upstream uses the same Material icons). */
    val icon: ImageVector
        get() = when (this) {
            APPEARANCE -> Icons.Outlined.Palette
            LIBRARY -> Icons.Outlined.CollectionsBookmark
            READER -> Icons.AutoMirrored.Outlined.ChromeReaderMode
            DOWNLOADS -> Icons.Outlined.GetApp
            PROGRESS -> Icons.Outlined.Sync
            BROWSE -> Icons.Outlined.Explore
            DATA_AND_STORAGE -> Icons.Outlined.Storage
            PRIVACY -> Icons.Outlined.Security
            ADVANCED -> Icons.Outlined.Code
            ABOUT -> Icons.Outlined.Info
        }
}

@Composable
fun SettingsCategory.title(): String {
    val strings = LocalShioriStrings.current
    return when (this) {
        SettingsCategory.APPEARANCE -> strings.settingsAppearance
        SettingsCategory.LIBRARY -> strings.settingsLibrary
        SettingsCategory.READER -> strings.settingsReader
        SettingsCategory.DOWNLOADS -> strings.settingsDownloads
        SettingsCategory.PROGRESS -> strings.settingsProgress
        SettingsCategory.BROWSE -> strings.settingsBrowse
        SettingsCategory.DATA_AND_STORAGE -> strings.settingsDataAndStorage
        SettingsCategory.PRIVACY -> strings.settingsPrivacy
        SettingsCategory.ADVANCED -> strings.settingsAdvanced
        SettingsCategory.ABOUT -> strings.settingsAbout
    }
}

/** The grey line under the title: what this group actually contains (upstream does the same). */
@Composable
fun SettingsCategory.subtitle(): String {
    val strings = LocalShioriStrings.current
    return when (this) {
        SettingsCategory.APPEARANCE -> strings.settingsAppearanceSummary
        SettingsCategory.LIBRARY -> strings.settingsLibrarySummary
        SettingsCategory.READER -> strings.settingsReaderSummary
        SettingsCategory.DOWNLOADS -> strings.settingsDownloadsSummary
        SettingsCategory.PROGRESS -> strings.settingsProgressSummary
        SettingsCategory.BROWSE -> strings.settingsBrowseSummary
        SettingsCategory.DATA_AND_STORAGE -> strings.settingsDataAndStorageSummary
        SettingsCategory.PRIVACY -> strings.settingsPrivacySummary
        SettingsCategory.ADVANCED -> strings.settingsAdvancedSummary
        SettingsCategory.ABOUT -> strings.settingsAboutSummary
    }
}
