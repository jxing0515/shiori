# `:core-archive` — JVM 移植清单（T3）

| 项 | 值 |
|---|---|
| 上游模块 | `komikku_img_upscale/core/archive`（7 个 Kotlin 文件） |
| 上游基准 | `815e1370eba51eb65cb781f41679e192389a3be0` |
| 包名 | 保持 `mihon.core.archive` |
| 范围 | ADR-0001 D3：桌面「CBZ/ZIP 优先」，加密 CBZ 与 libarchive 直通延后 |

## 1. 逐字移植

- `mihon/core/archive/ArchiveEntry.kt`（`name` / `isFile` / `isEncrypted`）
- `mihon/core/archive/EpubReader.kt`（只依赖 `ArchiveReader.getInputStream`，含 jsoup XML 解析）

## 2. 适配副本

| 文件 | 上游实现 | JVM 实现 | 说明 |
|---|---|---|---|
| `ArchiveReader.kt` | libarchive（JNI）+ `ParcelFileDescriptor` + `Os.mmap` + Android Keystore | `java.util.zip.ZipFile` | 公开面保持一致：`size`、`useEntries`、`getInputStream(name)`、`close()`、`encrypted`、`wrongPassword`、`archiveHashCode`；另加 `entries()`（Sequence）供逐条遍历。`encrypted=false`、`wrongPassword=null`（加密 CBZ 未支持） |
| `ZipWriter.kt` | libarchive `Archive.write*` + `ParcelFileDescriptor` | `java.util.zip.ZipOutputStream`（DEFLATED） | `write(file)` / `write(bytes, name)` / `close()`；`encrypt=true` 抛 `UnsupportedOperationException`（明确失败，不静默产出明文） |
| `UniFileExtensions.kt` | `UniFile` + `ContentResolver.openFileDescriptor` | `File.archiveReader()` / `File.epubReader()` | 桌面用 `java.io.File` |

## 3. 明确不移植

| 文件 | 阻塞点 | 去向 |
|---|---|---|
| `ArchiveInputStream.kt` | libarchive `Archive.readNew/readData/readNextHeader` | JVM `ArchiveReader` 直接基于 `ZipFile`，不再需要流式 libarchive 封装 |
| `CbzCrypto.kt` | `AndroidKeyStore`、`android.util.Base64`、`SecurityPreferences`、`ImageUtil`（Bitmap） | 加密 CBZ（下载器特性）延后；如果要支持，桌面应改用 JCE + 独立 keystore 文件，属独立决策 |

## 4. 验证

```powershell
.\gradlew.bat :core-archive:test
```

`ZipArchiveTest` 覆盖：写 CBZ（两页）→ 重新打开 → 校验条目顺序/文件名/字节内容；`useEntries`
序列化遍历；`File.archiveReader()` 扩展；加密写入必须显式失败；缺失条目返回 null。
