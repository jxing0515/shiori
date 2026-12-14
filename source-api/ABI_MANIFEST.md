# source-api JVM build — ABI manifest

` :source-api ` is Shiori's JVM build of Komikku's extension API. It exists so the
extension host and the domain layer can use `eu.kanade.tachiyomi.source.*` without any
Android runtime, while extensions — compiled against the **Android** artifact — still link
against the same class and member signatures.

Upstream baseline: `komikku_img_upscale@815e1370eba51eb65cb781f41679e192389a3be0`,
`source-api/src/{commonMain,androidMain}`.

## 1. Shape

* **Gradle module**: `:source-api` (plain `kotlin("jvm")`, not a KMP module).
* **Consumers**: `:domain`, `:data`, `:source-host`, `:desktop` (via `:source-host`).
* **Packages**: identical to upstream. Never rename a package or a class here — that would
  silently break extension loading.

Why not an extra KMP `jvm()` target: upstream mixes Android types into `commonMain`
(`android.net.Uri` in `Page.uri`, `Context`/`SharedPreferences` in `ConfigurableSource`,
`Application` in `HttpSource`). A KMP `commonMain` must compile for every target, and the
JVM target cannot see `android.*`. A plain JVM module keeps every upstream file in
`src/main/kotlin` verbatim and resolves `android.*` from a **compile-only** stub module
(`:android-compile-stubs`). That stub is never on a runtime classpath, so the UI process
never loads android bytecode (ADR-0001 D4/D5).

## 2. Ported verbatim

Copied byte-for-byte from upstream `commonMain` (blob hash can be checked with
`git show upstream/master:<path>`):

```
eu/kanade/tachiyomi/source/CatalogueSource.kt
eu/kanade/tachiyomi/source/ConfigurableSource.kt
eu/kanade/tachiyomi/source/PagePreviewSource.kt
eu/kanade/tachiyomi/source/Source.kt
eu/kanade/tachiyomi/source/SourceFactory.kt
eu/kanade/tachiyomi/source/UnmeteredSource.kt
eu/kanade/tachiyomi/source/model/{Filter,FilterList,MangasPage,Page,SChapter,SChapterImpl,SManga,SMangaImpl,SMangaUpdate,UpdateStrategy}.kt
eu/kanade/tachiyomi/source/online/{HttpSource,LoginSource,MetadataSource,FollowsSource,NamespaceSource,ParsedHttpSource,RandomMangaSource,ResolvableSource,UrlImportableSource}.kt
eu/kanade/tachiyomi/source/online/all/EhBasedSource.kt
eu/kanade/tachiyomi/util/{JsoupExtensions,RxExtension}.kt   (RxExtension: expect → JVM impl)
exh/source/{DelegatedHttpSource,EnhancedHttpSource,SourceIds}.kt
exh/metadata/**, exh/md/utils/MangaDexRelation.kt
xyz/nulldev/ts/api/http/serializer/{FilterSerializer,FilterSerializerModels}.kt
```

## 3. Deliberate deviations (JVM-only, extension ABI unaffected)

| Item | Upstream | Shiori JVM | Why |
|---|---|---|---|
| `androidx.preference.*` (T23) | Android AAR; `expect class PreferenceScreen` + `actual typealias androidx.preference.PreferenceScreen` | `typealias PreferenceScreen = androidx.preference.PreferenceScreen` plus a JVM implementation of the AAR subset in `src/main/kotlin/androidx/preference/` | Extensions are compiled against the Android artifact, so `setupPreferenceScreen(androidx.preference.PreferenceScreen)` must match the interface descriptor. T2 shipped an empty class with a different descriptor, which made extensions fail with `AbstractMethodError` when the host tried to read their settings. The implementation covers exactly the members installed extensions reference (verified by constant-pool scan + `javap`): Preference/Screen/Group/Category/Dialog/List/EditText/MultiSelect/TwoState/Switch/CheckBox and the two listener interfaces. No persistence lives in these classes — values stay in the extension's own `source_<id>` SharedPreferences. |
| `eu/kanade/tachiyomi/util/RxExtension.kt` | `expect suspend fun Observable<T>.awaitSingle()` | direct delegation to `tachiyomi.core.common.util.lang.awaitSingle` | Same signature, JVM implementation. |
| `dev.icerock.moko.resources.StringResource` | moko-resources generated type | data class with `resourceKey` | The i18n pipeline is ADR-0001 R1 (moko JVM vs Compose Resources); this keeps metadata call sites compiling. |
| `tachiyomi.i18n.MR` / `tachiyomi.i18n.sy.SYMR` | moko-generated resources | generated objects whose values are `StringResource(key)` | Same FQCN/properties; `stringResource()` returns the key until the i18n milestone. Only EH metadata info pairs use it. |
| `tachiyomi.core.common.i18n.stringResource` | Compose/Context resource lookup | returns `resourceKey` | Same API, no Android resources on the JVM. |
| `eu.kanade.tachiyomi.network.NetworkHelper` | upstream application interceptors + `Context.cacheDir` | Same FQCN/open members, named `CloudflareInterceptor` passes normal HTTP through and reports interactive challenges; cache under `java.io.tmpdir` | Komga 1.6.76 checks the interceptor list even for a private HTTP server. No WebView or challenge solving is provided. |
| `eu.kanade.tachiyomi.AppInfo` / `HttpSource.headers` (T67) | Public app/reader metadata; Kotlin lazy header delegate | Desktop app version and reader MIME types are available without the full Suwayomi jar. Keep the actual `headers$delegate` field. | Komga supplies its own preference-aware delegate and reads `AppInfo.getVersionName()` to build authenticated requests. See [T67](../docs/tasks/T67-komga-runtime.md). |
| `eu.kanade.tachiyomi.network.AndroidCookieJar` | `android.webkit.CookieManager` wrapper | in-memory `CookieJar` with the same public surface | `HttpSource.cookieJar` is typed `AndroidCookieJar` (ABI), the storage backend is not. No cross-process persistence (tracked below). |
| `android.net.Uri` fields | Android SDK | `:android-compile-stubs` compile-only class | Page.uri / UrlImportableSource / EH metadata keep upstream signatures. Runtime: Suwayomi's androidcompat in the host process; UI never touches these members. |
| `MetadataMangasPage` | present | **present** (restored) | It needed `exh.metadata.*`, which is now ported. No gap here. |
| `eu/kanade/tachiyomi/source/model/Filter.kt` — `Filter.Select` (T50) | `abstract class Select<V>` (also `abstract` in Mihon and Suwayomi's shipped `source-api`, and in keiyoushi's `extensions-lib` compile stub) | `open class Select<V>` — fields, constructors and members are descriptor-identical; only `ACC_ABSTRACT` is dropped | Old extension builds can carry `new Filter$Select` bytecode (the local Komga `1.6.76` jar does: `new` + Kotlin's synthetic default-args `<init>(String,Object[],int,int,DefaultConstructorMarker)`), which the JVM rejects with `InstantiationError` against an abstract class. Making the class concrete is a binary-compatible **superset**: the canonical subclassing style keeps linking to the same constructors, while direct instantiation starts working. The other `Filter` subclasses stay `abstract` — a bytecode scan of all 8 installed jars finds `Select` as the only abstract `Filter` subclass instantiated directly. Rationale and evidence: `docs/tasks/T50-ext-filter-select.md`. |

## 4. Runtime classpath guarantee

* `:android-compile-stubs` is consumed via `compileOnly` only. It does not appear in
  `runtimeClasspath` (verified with `:source-api:dependencies --configuration runtimeClasspath`
  and by the `:desktop` acceptance run).
* `ConfigurableSource.getSourcePreferences()` and `HttpSource.network` do reference
  `android.*`; they are only executable inside the extension host process, where Suwayomi's
  androidcompat provides those classes. UI code must not call them.

## 5. Verification

```bash
./gradlew :source-api:compileKotlin          # JVM ABI compiles
./gradlew :domain:compileKotlin              # consumer (T3) compiles
./gradlew :source-host:compileKotlin
```

T23 adds a binary check for the preference ABI: `javap -p` on `androidx.preference.Preference`,
`ListPreference`, `EditTextPreference`, `MultiSelectListPreference`, `TwoStatePreference`,
`SwitchPreferenceCompat`, `PreferenceScreen` shows the same descriptors the extensions reference
(captured by `_spike/pref_api_scan.py` from every installed extension jar).

Signature checks performed 2026-11-24 on JDK 21:

* `javap -p` on `Source`, `CatalogueSource`, `Source$DefaultImpls`, `Page`,
  `SManga`, `SChapter`, `FilterList` shows the same public members as the Android artifact
  (only `PreferenceScreen` differs, see table).
* `:source-api` runtime classpath contains no `android/` entries.
* T50 (2026-11-27, JDK 21): `javap -p -v` on `Filter$Select` before/after the relaxation differs
  only in the class access flags (`ACC_ABSTRACT` dropped); both constructors (`<init>(String,V[],int)`
  and the synthetic default-args one) and `getValues()` stay identical, so pre-compiled subclasses
  keep linking. `FilterSelectAbiTest` now pins this contract.

## 6. Known gaps / next milestones

1. **Cookie persistence** — `AndroidCookieJar` is in-memory; cookies die with the UI
   process. Extensions' login state is owned by Suwayomi anyway; only direct
   `HttpSource` use would need persistence.
2. **i18n** — string resources return keys until ADR-0001 R1 is resolved. This affects
   the EH metadata "info pairs" screen only.
3. **Android target** — this module intentionally has none: the Android build stays in the
   upstream `komikku_img_upscale` checkout (read-only). If Shiori ever needs to build an
   Android artifact, add a KMP `androidTarget()` and move the Android-specific files into
   `androidMain`; the JVM signatures above stay the reference for the desktop side.

