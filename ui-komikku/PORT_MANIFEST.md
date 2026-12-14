# ui-komikku — 移植清单（Port Manifest）

本模块只收 **从 Komikku `presentation-core` 复制、且已证明能在 JVM 上编译** 的源文件。
包名保持上游原样（`tachiyomi.presentation.core.*`），便于 `git cherry-pick` 与
`git diff upstream/master -- <path>` 逐行比对。

- 上游仓库：Komikku（`https://github.com/komikku-app/komikku`，衍生声明见仓库根目录 `NOTICE`）
- 上游基准 commit：`815e1370eba51eb65cb781f41679e192389a3be0`（2026-11-18，master）
- 上游目录前缀：`presentation-core/src/main/java/`
- 最近更新：2026-11-25（T34：书架卡片标记开关复用逐字 `LabeledCheckbox`，屏幕层重建；逐字 24 / 适配 6 不变；见 §四 T34）

## 一、逐字移植（VERBATIM，blob hash 与上游一致）

| 本仓库路径（`ui-komikku/src/main/kotlin/`） | 逐字 | 说明 |
|---|---|---|
| `tachiyomi/presentation/core/components/ActionButton.kt` | 是 | 底部操作按钮；依赖 `MaterialTheme.padding` |
| `tachiyomi/presentation/core/components/Badges.kt` | 是 | M1 新增：未读角标；依赖 `kotlinx-collections-immutable` |
| `tachiyomi/presentation/core/components/CollapsibleBox.kt` | 是 | M1 新增：详情页「简介」折叠区 |
| `tachiyomi/presentation/core/components/LabeledCheckbox.kt` | 是 | 设置项复选行；拖拽语义 `Role.Checkbox` |
| `tachiyomi/presentation/core/components/LazyColumnWithAction.kt` | 是 | M1 新增：带底部动作条的列表 |
| `tachiyomi/presentation/core/components/LazyGrid.kt` | 是 | M1 新增：`FastScrollLazyVerticalGrid`（依赖本目录适配版 `VerticalFastScroller`） |
| `tachiyomi/presentation/core/components/LazyList.kt` | 是 | M1 新增：`ScrollbarLazyColumn`（依赖 `util/Scrollbar` 适配版） |
| `tachiyomi/presentation/core/components/LinkIcon.kt` | 是 | M1 新增：链接图标（`LocalUriHandler` 为纯 Compose，桌面可用） |
| `tachiyomi/presentation/core/components/ListGroupHeader.kt` | 是 | 含 `// KMK -->` 上游定制（count 徽章、tonalElevation） |
| `tachiyomi/presentation/core/components/Pill.kt` | 是 | 徽标；两个重载，调用处需显式传 `style` 或 `fontSize` 消歧 |
| `tachiyomi/presentation/core/components/material/AlertDialog.kt` | 是 | M1 新增：Material3 对话框布局 |
| `tachiyomi/presentation/core/components/material/Constants.kt` | 是 | `MaterialTheme.padding` 间距体系 |
| `tachiyomi/presentation/core/components/material/IconToggleButton.kt` | 是 | M1 新增：书架网格/列表切换 |
| `tachiyomi/presentation/core/components/material/NavigationBar.kt` | 是 | M1 新增：无横向 spacer 的 M3 导航栏 |
| `tachiyomi/presentation/core/components/material/NavigationRail.kt` | 是 | M1 新增：桌面左侧导航栏（含 `header` 槽位） |
| `tachiyomi/presentation/core/components/material/PullRefresh.kt` | 是 | T10 新增：history/updates 下拉刷新 |
| `tachiyomi/presentation/core/components/material/Scaffold.kt` | 是 | M1 新增：M3 Scaffold 上游定制（insets/FAB 行为） |
| `tachiyomi/presentation/core/components/material/Surface.kt` | 是 | M1 新增：沿用上游 tonal elevation 实现 |
| `tachiyomi/presentation/core/components/material/Tabs.kt` | 是 | M1 新增：`TabText`（带 badge 的标签） |
| `tachiyomi/presentation/core/screens/LoadingScreen.kt` | 是 | M1 新增：加载态 |
| `tachiyomi/presentation/core/theme/Color.kt` | 是 | `ColorScheme.active`（强调色，桌面主题直接复用） |
| `tachiyomi/presentation/core/theme/Typography.kt` | 是 | `Typography.header` 文本样式 |
| `tachiyomi/presentation/core/util/LazyListState.kt` | 是 | M1 新增：滚动状态工具（FAB 展开、到底/到顶判断） |
| `tachiyomi/presentation/core/util/PaddingValues.kt` | 是 | M1 新增：`PaddingValues.plus` |

**逐字校验结果**：T4 时 23 / 23 `VERBATIM`（2026-11-24）；T10 新增 `material/PullRefresh.kt`，现为 **24 / 24**（`git hash-object` 与上游对应文件一致）。

## 二、适配移植（ADAPTED，文件内 `SHIORI-ADAPTED` 注释写明差异）

这些文件无法逐字复制（Android API / Android 专属注解），按 ADR-0001 D6 的移植门禁处理：
不伪造 Android 框架，按语义换成桌面等价物，并把差异锁在最小范围。

| 文件 | 上游依赖 | 桌面适配 | 差异行数 |
|---|---|---|---|
| `components/CircularProgressIndicator.kt` | `androidx.compose.ui.tooling.preview.Preview`（Android 工具链） | 删除 `@Preview` 预览函数（dev-only，不参与运行） | 文件头注释 + 删除 1 个预览函数 |
| `components/VerticalFastScroller.kt` | `android.view.ViewConfiguration`、`Modifier.systemGestureExclusion()` | 内联 Android 默认常量（滚动条淡出 100ms）；手势排除在桌面为空操作 | 3 处 |
| `screens/EmptyScreen.kt` | moko-resources `StringResource` + `stringResource()`（需要 Context） | 入参改为 `String`；`EmptyScreenAction.label: String`；去掉 `stringResource` 调用 | 2 个 API 签名 |
| `screens/InfoScreen.kt` | `@PreviewLightDark`（Android 工具链） | 删除预览函数；**T41**：新增可空参数 `contentMaxWidth: Dp? = null`（引导页内容列），`null` == 上游全宽行为 | 文件头注释 + 删除 1 个预览函数 + 1 个可选参数 |
| `util/Modifier.kt` | `WindowInsets.isImeVisible`（软键盘） | 删除 `clearFocusOnSoftKeyboardHide`（软键盘专属；桌面硬键盘不需要） | 删除 1 个函数 |
| `util/Scrollbar.kt` | `android.view.ViewConfiguration`、`LocalContext`（滚动条粗细/时长） | 粗细由 `LocalDensity` + `4.dp` 推导；时长内联 Android 默认值（3000/100ms）；删除预览 | 4 处 |

**逐字校验命令（可复跑）**：

```powershell
$pairs = @(
  @('ui-komikku/src/main/kotlin/tachiyomi/presentation/core/components/ActionButton.kt','presentation-core/src/main/java/tachiyomi/presentation/core/components/ActionButton.kt'),
  # …（完整列表见上表；ADAPTED 的 6 个文件不在校验列表内）
)
foreach ($p in $pairs) {
  $local = (git hash-object -- $p[0]).Trim()
  $up = (git rev-parse "upstream/master:$($p[1])").Trim()
  $same = if ($local -eq $up) { 'VERBATIM' } else { 'DIFFERS' }
  "{0,-10} {1}" -f $same, ($p[0] -split '/')[-1]
}
```

## 三、LocalContext / Android 语义处理（与 ADR-0001 D6 对齐）

`presentation-core` 中触碰 Android 语义的文件只有 3 个（`VerticalFastScroller`、`util/Scrollbar`、
`i18n/Localize`），T4 的处理：

| 上游文件 | 处理 | 落地位置 |
|---|---|---|
| `components/VerticalFastScroller.kt` | 适配（常量内联、手势排除空操作） | `ui-komikku`（本清单第二节） |
| `util/Scrollbar.kt` | 适配（`LocalDensity` 代替 `LocalContext`） | `ui-komikku`（本清单第二节） |
| `i18n/Localize.kt` | **不移植**：`stringResource()` 依赖 moko-resources + `LocalContext` | 由 Shiori 自有 `LocalShioriStrings`（`ui-shiori/.../platform/ShioriStrings.kt`）承担 |

UI 进程中不存在 `LocalContext` 的伪造实现。`app.shiori.ui.ShioriFlowTest` 有一条断言直接检查
UI classpath 上不存在 `android/content/Context.class`、`android/view/View.class`、`android/os/Build.class`。

## 四、未移植文件与原因

| 文件 | 阻塞点 | 处理方向 |
|---|---|---|
| `components/AdaptiveSheet.kt` | `androidx.activity.compose.BackHandler` | 桌面无系统返回；等设置页/弹窗需要时用桌面重写（D6 gate c） |
| `components/SectionCard.kt` | moko `StringResource` | 与 `EmptyScreen` 同法改造后再移植 |
| `components/SettingsItems.kt` | moko + `tachiyomi.core.common.preference` | 设置页（M3）随偏好存储一起移植 |
| `components/Slider.kt` | `androidx.annotation.IntRange` | 桌面用 material3 `Slider` 或去掉注解后适配 |
| `components/TwoPanelBox.kt`、`screens/EmptyScreen` 依赖面 | 纯 Compose | 需要双栏布局时逐字复制即可 |
| `mihon/presentation/core/util/PagingDataUtil.kt` | `androidx.paging.compose` | R3 已确认 `paging-common` 有 JVM 变体；`paging-compose` 在 CMP 下待验证，T6 接分页时处理 |
| `i18n/Localize.kt` | 见上 | Shiori 自有字符串门面 |

### T26：更新失败列表 / Onboarding / 空态（均为 `:app` 模块代码）

T26 参照的三处上游界面同样不在本模块移植范围，**没有新增逐字文件**；复用逐字
`InfoScreen`、`EmptyScreen`、`ListGroupHeader`，屏幕层重建（详见 `docs/tasks/T26-missing-screens.md` §2）：

| 上游文件 | 阻塞点 | 处理 |
|---|---|---|
| `ui/libraryUpdateError/LibraryUpdateErrorScreen.kt` + `LibraryUpdateErrorScreenModel.kt` | Voyager `Screen`/`ScreenModel`、`Injekt`、domain 交互器、Android 资源 | `screens/LibraryUpdateErrorsScreen.kt` 重建；数据读上游同名表 |
| `presentation/libraryUpdateError/LibraryUpdateErrorScreen.kt` | app `AppBar`/`Scaffold`、`FastScrollLazyColumn`、`MangaCover`、`SwipeToDismissBox`、选择/迁移 action mode、moko 资源 | `ShioriTopBar` + 行内删除；选择/迁移不在本期 |
| `presentation/libraryUpdateError/components/LibraryUpdateErrorUiItem.kt` | `MangaCover`、domain `MangaCover`、app 动画/工具 | 行组件按语义重建 |
| `presentation/more/onboarding/OnboardingScreen.kt` | Voyager、`BackHandler`、`soup` 转场、moko 资源 | `InfoScreen` 外壳 + 单页内容重建 |
| `presentation/more/onboarding/{ThemeStep,StorageStep,PermissionStep,GuidesStep}.kt` | Android 主题 API、SAF 目录选择、运行时权限、恢复备份 | 桌面无对应物：合并为说明性分区（语言/目录/扩展/备份），不放假控件 |
| `presentation/more/settings/screen/SettingsAdvancedScreen.kt`（引导入口） | app 设置页 | Shiori 高级设置页新增「重新显示引导」 |

### T24：漫画详情页操作面（`app/` 模块，非 `presentation-core`）

T24 参考的上游文件都不在本模块的移植范围（它们在 `:app`，依赖 Voyager/Injekt/Android/domain），
因此**没有新增逐字文件**；交互语义在 `:ui-shiori` 屏幕层重建，组件仍复用本模块的逐字组件
（`LabeledCheckbox`、`ListGroupHeader`、`Pill`、`ActionButton`、`CollapsibleBox`、`ScrollbarLazyColumn`）。
逐文件原因（详见 `docs/tasks/T24-manga-detail-actions.md` §2）：

| 上游文件 | 阻塞点 | 处理 |
|---|---|---|
| `ui/manga/MangaScreen.kt` | Voyager `Screen`/`ScreenModel`、`Injekt`、domain 实体、`LocalContext`、Intent/WebView | 屏幕层重建（`:ui-shiori/screens/MangaScreen.kt`） |
| `ui/manga/MangaScreenModel.kt` | `Injekt`、`DownloadManager`、tracker 登录、Android service | 取用到的语义，交由 `:desktop` 仓库调用 |
| `ui/manga/EditMangaDialog.kt` | `AndroidView` + ViewBinding XML、`ChipGroup`/`SpinnerAdapter`、`ColorStateList`、Coil | Material3 对话框重建 |
| `ui/manga/track/TrackInfoDialog.kt` | tracker 登录/服务（本版本未接入） | 不移植；入口只给「尚未接入」说明 |
| `presentation/manga/components/MangaToolbar.kt` | app 模块 `AppBar`/`AppBarActions`、Voyager `LocalNavigator`、Android `R` | `ShioriTopBar` + `DropdownMenu` 重建 |
| `presentation/manga/components/MangaBottomActionMenu.kt` | `R.drawable`、`LocalConfiguration`/`LocalHapticFeedback`、`isTabletUi`、app `DownloadDropdownMenu` | 多选工具条重建 |
| `presentation/manga/ChapterSettingsDialog.kt` | app `TabbedDialog`、`SortItem`/`TriStateItem`/`RadioItem`、moko 资源 | `ChapterViewBar`（排序下拉 + 筛选 Chip）重建 |
| `presentation/manga/components/MangaDialogs.kt`（`ClearMangaDialog`） | moko `StringResource`、`tachiyomi.core.common.preference.CheckboxState` | `MangaDeleteDialog` 重建（复用逐字 `LabeledCheckbox`） |
| `presentation/manga/components/MangaChapterListItem.kt` | `LocalContext`/`R`、封面加载、下载状态机 | 既有 `ChapterRow` 增加多选/长按参数 |

其余文件（`SettingsItems`、`WheelPicker`、`icons/*` 等）属于“尚未接入的功能”，不是“不能移植”，
接入对应界面时按同一规则处理并登记到本表。

### T33：书架筛选/排序面板（`app/` 与 `presentation-core` 组件组合）

T33 的面板（筛选 / 排序 / 显示 / 分组）同样**没有新增逐字文件**，逐字清单仍为 24 / 适配 6。
原因逐文件登记（详见 `docs/tasks/T33-library-filter-sort.md` §2）：

| 上游文件 | 阻塞点 | 处理 |
|---|---|---|
| `ui/library/LibrarySettingsScreenModel.kt` | Voyager `ScreenModel` + Injekt + domain 交互器（`SetDisplayMode` / `SetSortModeForCategory`） | 设置读写走 `:ui-shiori` 的 `SettingsStore` seam（上游同名键与序列化格式） |
| `presentation/library/LibrarySettingsDialog.kt` | app `TabbedDialog`、`SortItem`/`SliderItem`/`SettingsChipRow`/`IconItem`/`TriStateItem`、moko 资源、`AdaptiveSheet`（Android `BackHandler`） | `screens/LibrarySettingsPanel.kt` 屏幕层重建：M3 `PrimaryTabRow` + `FilterChip` + `Slider`，四 tab 结构与交互语义一致 |
| `presentation/library/components/LibraryPager.kt` | `HorizontalPager` + `LocalConfiguration.orientation`（Android 窗口方向） | `screens/LibraryScreen.kt` 按 `LibraryDisplayMode` 分支渲染；列数来自桌面的测量宽度（T28） |
| `presentation/library/components/{LibraryCompactGrid,LibraryComfortableGrid,LibraryList}.kt` | `LibraryItem`/`LibraryManga`/`MangaCover` domain 实体、Coil、下载/语言/源角标 | `components/LibraryItems.kt` 重建五种 item 布局（紧凑/松散/列表/仅封面/全景），封面走 `ShioriCover` 门面 |
| `presentation/library/components/CommonMangaItem.kt` | 同上 + `MangaCover` 枚举、`DebugToggles`、moko `stringResource` | 标题叠加、3:2 全景比例、未读角标按上游语义重建（`PANORAMA_RATIO`、`CoverTextOverlay` 渐变） |
| `domain/library/model/{LibrarySort,LibraryDisplayMode}.kt` | `:ui-shiori` 不依赖 `:domain`（ADR-0003 D1） | `app.shiori.ui.model.LibraryViewPreferences.kt` 持有同值 DTO 与**上游相同的序列化字符串**，持久化键也一致 |


### T34：书架卡片标记开关（复用逐字组件，无新增逐字文件）

T34 的八个开关（已下载章节数 / 未读 / 本地 / 语言 / 使用语言图标 / 源图标 / 继续阅读 / 分类标签）
全部是屏幕层重建：标记组件在 `ui-shiori/components/LibraryItems.kt`，设置行直接复用本模块的
**逐字** `components/LabeledCheckbox.kt`（无修改）。逐字 24 / 适配 6 不变，逐文件说明：

| 上游文件 | 阻塞点 | 处理 |
|---|---|---|
| `presentation/library/components/CommonMangaItem.kt`（badge 槽位） | `MangaCover`/domain `LibraryItem`、Coil、moko 资源 | `LibraryItems.kt` 的 `CoverBadgesStart/CoverBadgesEnd` 按上游槽位重建（左上下载+未读，右上本地+语言+源图标） |
| `presentation/library/components/LibraryBadges.kt` | `MangaCover`/`LibraryItem`、`BadgeGroup`、下载缓存 | 数字 badge 与本地/语言/源标记按语义重建；源图标复用 T29 的 `SourceIcon`（含无图标时首字母降级） |
| `presentation/library/LibrarySettingsDialog.kt`（DisplayPage 的 badge 组） | moko `StringResource`、`CheckboxItem` 依赖 `Preference` | 显示 tab 内的 `BadgeToggle` 复用逐字 `LabeledCheckbox`，开关状态走 `SettingsStore` |
| `domain/library/service/LibraryPreferences.kt`（键名） | `:ui-shiori` 不依赖 `:domain` | 键名在 `SettingsKeys` 中沿用上游（`display_download_badge` 等）；无对应上游键的「显示分类标签」用 Shiori 键并在注释说明 |
