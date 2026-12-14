package app.shiori.ui.data

/**
 * T35: 数据与存储 — what the desktop actually keeps on disk.
 *
 * Upstream Komikku opens `SettingsScreen(Destination.DataAndStorage)` and shows the storage
 * directory plus the backup/restore section. Shiori has the same data root (ADR-0003), but the
 * backup engine (`BackupManager`, T25) has no UI yet, so this page reports the four real
 * directories and their measured size, and states the backup gap instead of drawing dead buttons.
 *
 * The numbers are measured, never guessed: [StorageUsageStore] walks the directories on IO and
 * the screen renders `null` as "unavailable" rather than a fake `0 B`.
 */
data class StorageUsage(
    val dataDirectory: String,
    val logDirectory: String,
    val downloadDirectory: String,
    val cacheDirectory: String,
    /** Size of the whole data root (downloads, cache and logs are part of it). */
    val totalBytes: Long,
    val downloadBytes: Long,
    val cacheBytes: Long,
    val logBytes: Long,
)

/**
 * Read-only seam over the real paths of the running process.
 *
 * `:desktop` implements it on `DataLocator` + the runtime's directories; previews and tests pass
 * a fake (or [UnavailableStorageUsageStore]) so the screen renders without touching disk.
 */
interface StorageUsageStore {
    /** Current measurement, or `null` when this environment has no real storage root. */
    suspend fun usage(): StorageUsage?
}

/** Preview/test default: the page still renders, and honestly says the numbers are unavailable. */
object UnavailableStorageUsageStore : StorageUsageStore {
    override suspend fun usage(): StorageUsage? = null
}

/** Test helper: a fixed snapshot, no disk access. */
class FixedStorageUsageStore(private val snapshot: StorageUsage?) : StorageUsageStore {
    override suspend fun usage(): StorageUsage? = snapshot
}
