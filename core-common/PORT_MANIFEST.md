# `:core-common` — JVM 移植清单（T3）

| 项 | 值 |
|---|---|
| 上游模块 | `komikku_img_upscale/core/common`（`:core:common`，57 个 Kotlin 文件） |
| 上游基准 | `815e1370eba51eb65cb781f41679e192389a3be0`（见 `docs/guides/upstream-base.txt`） |
| 本模块目标 | 纯 JVM（零 `android.*` 运行时依赖），供 `:domain`、`:data`、`:core-archive`、`:desktop` 使用 |
| 包名策略 | **保持上游包名**（`eu.kanade.tachiyomi.*`、`exh.*`、`tachiyomi.core.common.*`、`mihon.core.common.*`），cherry-pick 干净 |

## 1. 逐字移植（verbatim，未改内容）

来自 `core/common/src/main/kotlin` 的同路径文件：

- `eu/kanade/tachiyomi/network/`：`DohProviders.kt`、`HttpException.kt`、`NetworkPreferences.kt`、`OkHttpExtensions.kt`、`ProgressListener.kt`、`ProgressResponseBody.kt`、`Requests.kt`
- `eu/kanade/tachiyomi/network/interceptor/`：`SpecificHostRateLimitInterceptor.kt`、`UncaughtExceptionInterceptor.kt`、`UserAgentInterceptor.kt`
- `eu/kanade/tachiyomi/util/lang/Hash.kt`
- `exh/pref/DelegateSourcePreferences.kt`
- `exh/util/ListUtil.kt`、`StringBuilderExtensions.kt`、`StringUtil.kt`
- `mihon/core/common/extensions/JsonObject.kt`、`mihon/core/common/utils/Set.kt`
- `tachiyomi/core/common/Constants.kt`
- `tachiyomi/core/common/preference/CheckboxState.kt`、`InMemoryPreferenceStore.kt`、`Preference.kt`、`PreferenceStore.kt`、`TriState.kt`
- `tachiyomi/core/common/storage/FolderProvider.kt`
- `tachiyomi/core/common/util/QuerySanitizer.kt`
- `tachiyomi/core/common/util/lang/BooleanExtensions.kt`、`CoroutinesExtensions.kt`、`RxCoroutineBridge.kt`、`SortUtil.kt`
- `tachiyomi/core/common/util/system/LogcatExtensions.kt`、`UrlUtils.kt`

## 2. 适配副本（上游文件 + 最小 JVM 改动，逐条说明）

| 文件 | 上游写法 | JVM 改动 | 理由 |
|---|---|---|---|
| `eu/kanade/tachiyomi/network/interceptor/RateLimitInterceptor.kt` | `android.os.SystemClock.elapsedRealtime()` | 文件内私有 `elapsedRealtime() = System.nanoTime()/1_000_000` | 等价单调时钟 |
| `eu/kanade/tachiyomi/util/lang/StringExtensions.kt` | `androidx.core.text.parseAsHtml()` | `org.jsoup.parser.Parser.unescapeEntities(this, false)` | 上游只是拿文本，jsoup 是已用依赖 |
| `exh/log/Logging.kt` | XLog + `android.util.Log` | `shiori.log.JvmLog` 后端；公开函数/`LogLevel` 形状不变 | 日志后端替换（ADR D4） |
| `exh/log/ResettableLogger.kt` | `com.elvishew.xlog.Logger` | `exh.log.Logger` | 同上 |
| `exh/log/EHLogLevel.kt` | `Context` + SharedPreferences + moko `StringResource` | `PreferenceStore` 初始化 + 纯字符串标题（i18n 待 M3） | ADR R1/D4 |
| `exh/log/EHNetworkLogging.kt` | `XLog.tag(...).build()` | `Loggers.tag(...)` | 同上 |

## 3. 新增（上游不存在，Shiori 自有）

| 文件 | 作用 |
|---|---|
| `shiori/log/JvmLog.kt` | JVM 日志后端：stderr + 可选文件（`<dataDir>/logs/shiori.log`）+ sink，按 `LogPriority` 数值过滤 |
| `logcat/Logcat.kt` | `com.squareup.logcat` 的 JVM 等价 API（`logcat.LogPriority`、`Throwable.asLog()`、`Any.logcat(...)`）。**这是第三方库 API 的替身，不是 Android 框架 stub**；没有它就得改 40+ 个上游文件的 import |
| `tachiyomi/core/common/preference/JvmPreferenceStore.kt` | SharedPreferences 替代：单 JSON 文件、原子写（temp + `ATOMIC_MOVE`）、`Preference<T>` 语义与 `changes()` Flow 保持一致 |

## 4. 明确不移植（Android-only，延后处理，附替代方案）

| 上游文件 | 阻塞点 | 桌面替代 / 里程碑 |
|---|---|---|
| `network/AndroidCookieJar.kt` | `android.webkit.CookieManager` | 由宿主进程（D5）持有 Cookie；UI 进程不直连源 |
| `network/interceptor/CloudflareInterceptor.kt`、`WebViewInterceptor.kt` | `WebView` / `WebViewClient` / `Toast` | M1/M3：宿主进程内由 AndroidCompat 处理，或 KCEF |
| `network/JavaScriptEngine.kt` | `Context` + QuickJS-Android | 宿主进程（source-api 运行时） |
| `network/NetworkHelper.kt` | `Context.cacheDir` + `AndroidCookieJar` + `CloudflareInterceptor` | M1：网络栈归扩展宿主；UI 进程只走 IPC |
| `util/storage/DiskUtil.kt` | `MediaScannerConnection`、`StatFs`、`Uri` | M2：`java.nio.file.FileStore` |
| `util/system/DensityExtensions.kt` | `Resources` | 不需要（Compose `LocalDensity`） |
| `util/system/DeviceUtil.kt` | `ActivityManager`、`Build` | M2：`Runtime`/`OperatingSystemMXBean` |
| `util/system/GLUtil.kt` | OpenGL ES | 不需要（Skia 由 Compose 提供） |
| `util/system/ToastExtensions.kt` | `Toast` | 用 `LocalShioriHost`（D6） |
| `util/system/WebViewUtil.kt` | `WebView`、`CookieManager` | M3 |
| `util/system/ImageUtil.kt` | `Bitmap`/`BitmapFactory`/`ExifInterface` | M2：Skia/`javax.imageio` |
| `i18n/Localize.kt` | moko-resources + `Context` | M3（ADR R1） |
| `preference/AndroidPreference.kt`、`AndroidPreferenceStore.kt` | SharedPreferences | 已由 `JvmPreferenceStore` 取代（见 §3） |
| `storage/AndroidStorageFolderProvider.kt`、`UniFileTempFileManager.kt` | `Environment`、`FileUtils`、`UniFile` | M2：`java.nio.file` + 数据目录 |
| `storage/UniFileExtensions.kt` | `com.hippo.unifile.UniFile` | 同上 |
| `security/SecurityPreferences.kt`、`PrivacyPreferences.kt` | moko `StringResource` 标题 | `PrivacyPreferences` 无 Android 依赖，可直接移植（T3 未用到，暂缓）；`SecurityPreferences` 待 M3 |

## 5. 依赖映射

| 上游 | 本模块 |
|---|---|
| `api(libs.logcat)` | 自建 `logcat` 兼容包（§3） |
| `api(libs.rxjava)` | `io.reactivex:rxjava:1.3.8`（纯 JVM） |
| `api(okhttp/*)`、`okio` | 同上游 5.3.2 / 3.17.0 |
| `api(kotlinx-coroutines)`、`serialization` | 1.11.0 |
| `implementation(libs.preferencektx)` | 删除（SharedPreferences 专属） |
| `implementation(libs.unifile)` / `libarchive` | 删除（无 JVM 实现，M2 再评估） |
| `implementation(libs.image.decoder)` | 删除（超分/图解码不在 T3） |
| `implementation(libs.bundles.js.engine)` | 删除（宿主进程负责） |
| `implementation(sylibs.xlog)`、`exifinterface` | 删除 |
| `implementation(projects.i18n)`、`i18nSy` | 删除（M3 资源方案） |
| — | `kotlinx-coroutines-swing`（为 `Dispatchers.Main` 提供 Swing EDT，桌面唯一实现） |

## 6. 验证

```powershell
cd <repo-root>
.\gradlew.bat :core-common:test
```

覆盖：

- `JvmPreferenceStoreTest`：模拟「一次运行写入 → 重开读回」（String/Long/Int/Float/Boolean/StringSet/枚举/List<Long>）、
  `isSet()/delete()/defaultValue()` 语义、`logcat` 门面落到 JVM 日志 sink。
- 全模块编译（`:core-common:compileKotlin`）证明零 `android.*` 编译依赖；运行时 classpath 同理（没有任何 Android artifact）。
