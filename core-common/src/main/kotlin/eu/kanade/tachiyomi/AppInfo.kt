package eu.kanade.tachiyomi

/** App identity exposed to extension bytecode, including in the slim portable host. */
object AppInfo {
    const val VERSION_NAME = "1.21.1"

    fun getVersionCode(): Int = 12101 // major * 10000 + minor * 100 + patch
    fun getVersionName(): String = VERSION_NAME
    fun getSupportedImageMimeTypes(): List<String> = listOf(
        "image/jpeg", "image/png", "image/gif", "image/webp", "image/avif", "image/bmp",
    )
}




