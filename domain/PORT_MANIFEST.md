# `:domain` — JVM 移植清单（T3）

| 项 | 值 |
|---|---|
| 上游模块 | `komikku_img_upscale/domain`（172 个 Kotlin 文件） |
| 上游基准 | `815e1370eba51eb65cb781f41679e192389a3be0` |
| 插件变化 | 上游 `kotlin("android")` → 本模块 `kotlin("jvm")` |
| 依赖变化 | `sqldelight-android-paging` → `androidx.paging:paging-common`（3.3.6，KMP 有真实 `jvm` 变体）|
| 包名 | 全部保持上游（`tachiyomi.domain.*`、`mihon.domain.*`、`exh.source.*`、`eu.kanade.tachiyomi.extension.model`）|
| 接口签名 | **仓库接口与实体字段保持不变**（逐字文件），仅下述 3 个文件做 JVM 适配 |

## 1. 逐字移植

除 §2 列出的 3 个文件外，`domain/src/main/java/**` 其余 **169 个文件逐字复制**，包含：

- `tachiyomi.domain.{category,chapter,history,library,manga,release,source,track,updates}`
  的 `model`/`repository`/`interactor`/`service`
- `tachiyomi.domain.libraryUpdateError{,Message}`
- `mihon.domain.{chapter,extension,manga,upcoming}`
- `exh.source.DomainSourceHelpers` / `ExhPreferences`

## 2. 适配副本

| 文件 | 上游写法 | JVM 改动 | 理由 |
|---|---|---|---|
| `tachiyomi/domain/manga/model/Manga.kt` | `android.annotation.SuppressLint` | `@Suppress("UnsafeOptInUsageError")` | 纯注解，语义等价；`@Immutable` 仍来自 Compose runtime（compileOnly） |
| `tachiyomi/domain/library/model/LibraryGroup.kt` | 返回 moko `StringResource` | 返回 `String` 的 `groupTypeName(type)` | moko-resources 需要 Android 资源（ADR-0001 R1），M3 再定方案 |
| `eu/kanade/tachiyomi/extension/model/Extension.kt` | `val icon: Drawable?` | `val iconBytes: ByteArray? = null` | 桌面无 Android Drawable；扩展图标由宿主进程（D5）以字节返回 |

## 3. 明确不移植

| 文件 | 阻塞点 | 去向 |
|---|---|---|
| `tachiyomi/domain/storage/service/StorageManager.kt` | `android.content.Context`、`Intent`、`Activity`、`Environment`、`ActivityResultContracts`、moko `MR` | M2/M3：桌面文件选择（`java.awt.FileDialog`）+ D6 `LocalShioriHost`。`StoragePreferences.kt`（纯 PreferenceStore）已保留 |

## 4. 依赖映射

| 上游 | 本模块 |
|---|---|
| `implementation(projects.sourceApi)` | 同（`:source-api` 的 JVM 构建，T2 交付；以 `api` 暴露） |
| `implementation(projects.core.common)` | `:core-common`（JVM） |
| `api(libs.sqldelight.android.paging)` | `api(libs.paging.common)`（Paging 3 JVM；ADR R3 结论：可用） |
| `implementation(libs.unifile)` | 删除（domain 只在 `StorageManager` 用到 `UniFile`，该文件不移植） |
| `compileOnly(compose.runtime.annotation)` | `compileOnly(libs.compose.runtime)` |
| kotlinx coroutines / serialization | 保留（1.11.0） |
| `testImplementation(libs.bundles.test)` | 保留（JUnit 5 + Kotest + MockK） |

## 5. 运行时注意（Injekt）

`Manga`、`MangaCover`、`HistoryWithRelations`、`UpdatesWithRelations` 通过
`uy.kohesive.injekt.injectLazy()` 读取「自定义漫画信息/封面」等运行时单例（上游就是这样，不是移植引入的）。
JVM 侧使用 Injekt 是可行的（ADR-0001 D4 表格：Injekt 在 Suwayomi 探针里初始化成功），但**在 Injekt 注册
`GetCustomMangaInfo` 等工厂之前**，访问这些惰性属性会抛异常。数据层测试刻意只读非惰性字段。
桌面接线（T6）必须在启动时注册。

## 6. 验证

```powershell
cd <repo-root>
.\gradlew.bat :domain:compileKotlin
```

（`:domain` 的运行时行为由 `:data` 的 `LibraryPersistenceTest` 覆盖：实体→仓库→SQLite→读回。）
