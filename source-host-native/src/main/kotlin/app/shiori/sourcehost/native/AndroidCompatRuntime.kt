package app.shiori.sourcehost.native

import android.app.Application
import android.content.Context
import app.shiori.sourcehost.api.SourceHostException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import exh.pref.DelegateSourcePreferences
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.TypeReference
import java.lang.reflect.Method
import java.lang.reflect.Type
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

/**
 * Boots only Suwayomi's AndroidCompat, without the Suwayomi server:
 *
 *   1. `AndroidCompatInitializer.init()`            -> config modules on GlobalConfigManager
 *   2. `startKoin(androidCompatModule(), configManagerModule())`
 *      -> the missing `ConfigManager` definition this task was blocked on
 *   3. `AndroidCompat().getContext()`               -> emulated Context (fake filesystem)
 *   4. Injekt bridge                                -> Application / Context / NetworkHelper
 *   5. Android main looper on a daemon thread       -> Handler(Looper.getMainLooper()) keeps working
 *
 * Everything Suwayomi-specific is reached through reflection, so no `suwayomi.tachidesk.*`
 * class is compiled against. The only hard requirement is suwayomi.jar being on the runtime
 * classpath (for androidcompat + android.*).
 *
 * T7 — portable data root. AndroidCompat resolves its filesystem from
 * `System.getProperty("suwayomi.tachidesk.config.server.rootDir", AppDirs("Tachidesk").userDataDir)`
 * (verified in `xyz.nulldev.ts.config.ApplicationRootDirKt`). Without intervention a package
 * would silently write into `%LOCALAPPDATA%\Tachidesk` and stop being movable. Passing
 * [hostDataDir] sets that property *before* AndroidCompat reads it, so everything the host
 * creates (files/cache/prefs/databases) lands inside the package. Measured by
 * [hostDirectories] and asserted by the T7 acceptance run.
 */
class AndroidCompatRuntime(
    /** Package-local directory for the emulated Android filesystem; `null` keeps the platform default. */
    private val hostDataDir: Path? = null,
) {

    lateinit var context: Context
        private set

    lateinit var application: Application
        private set

    lateinit var network: NetworkHelper
        private set

    private var started = false

    fun start() {
        if (started) return
        started = true

        // 0. Redirect the emulated Android filesystem into the package (must happen before the
        //    initializer reads it). This is what makes the zip movable: without it AndroidCompat
        //    would use %LOCALAPPDATA%\Tachidesk.
        hostDataDir?.let { dir ->
            Files.createDirectories(dir)
            System.setProperty(ANDROID_COMPAT_ROOT_PROPERTY, dir.toAbsolutePath().normalize().toString())
        }

        // 1. config modules (FilesConfigModule / ApplicationInfoConfigModule / SystemConfigModule)
        val initClass = Class.forName("xyz.nulldev.androidcompat.AndroidCompatInitializer")
        initClass.getDeclaredConstructor().newInstance()
            .also { initClass.getMethod("init").invoke(it) }

        // 2. Koin with the missing ConfigManager definition
        val koinAppClass = Class.forName("org.koin.core.KoinApplication")
        val companion = koinAppClass.getField("Companion").get(null)
        val koinApp = companion.javaClass.getMethod("init").invoke(companion)
        val compatModule = Class.forName("xyz.nulldev.androidcompat.AndroidCompatModuleKt")
            .getMethod("androidCompatModule").invoke(null)
        val configModule = Class.forName("xyz.nulldev.ts.config.ConfigManagerModuleKt")
            .getMethod("configManagerModule").invoke(null)
        koinApp.javaClass.getMethod("modules", List::class.java)
            .invoke(koinApp, listOf(compatModule, configModule))
        Class.forName("org.koin.core.context.DefaultContextExtKt")
            .getMethod("startKoin", koinAppClass).invoke(null, koinApp)

        // 3. real Context + Application
        val compat = Class.forName("xyz.nulldev.androidcompat.AndroidCompat")
            .getDeclaredConstructor().newInstance()
        context = compat.javaClass.getMethod("getContext").invoke(compat) as Context
        application = Application()
        compat.javaClass.getMethod("startApp", Application::class.java).invoke(compat, application)

        // 4. Injekt bridge. Injekt 1.16 exposes a top-level `Injekt: InjektScope`; extension
        // code does `Injekt.get<Application>()`, so the bindings must live in that scope.
        // NetworkPreferences/DelegateSourcePreferences are requested by HttpSource's lazy
        // `network` initializer (`Injekt.get()` typed by NetworkHelper's constructor).
        val store = InMemoryPreferenceStore()
        val netPreferences = NetworkPreferences(store)
        val delegatePreferences = DelegateSourcePreferences(store)
        network = NetworkHelper(context, netPreferences, delegatePreferences)
        Injekt.addSingleton(Ref<Application>(Application::class.java), application)
        Injekt.addSingleton(Ref<Context>(Context::class.java), context)
        Injekt.addSingleton(Ref<NetworkHelper>(NetworkHelper::class.java), network)
        Injekt.addSingleton(Ref<NetworkPreferences>(NetworkPreferences::class.java), netPreferences)
        Injekt.addSingleton(
            Ref<DelegateSourcePreferences>(DelegateSourcePreferences::class.java),
            delegatePreferences,
        )
        // Some extensions resolve their JSON codec through Injekt (e.g. nhentai's metadata
        // parsing); without this binding a second source fails while the first one works.
        // Tolerant settings match what extensions expect from the app-side Json instance.
        Injekt.addSingleton(
            Ref<Json>(Json::class.java),
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                coerceInputValues = true
            },
        )

        // 5. Android main looper. Must be last: extensions are only loaded after start() returns
        //    (NativeSourceHost.loaded() -> runtime.start() -> ExtensionLoader.loadAll()), so every
        //    extension constructor already finds a prepared looper.
        startMainLooper()
    }

    /**
     * Boots the Android main looper the way Suwayomi does in `ServerSetupKt.applicationSetup()`
     * (`suwayomi.tachidesk.server.LooperThread`). AndroidCompat itself never prepares it.
     *
     * T48 root cause A: extensions may touch the looper while being constructed — Komga runs
     * `private val handler = Handler(Looper.getMainLooper())` in its constructor, and
     * `android.os.Handler` dereferences `looper.mQueue`, so `ExtensionLoader.loadAll()` failed with
     * `NullPointerException: Cannot read field "mQueue" because "looper" is null` and the jar
     * contributed 0 sources instead of 3.
     *
     * Constraints that are deliberate, not incidental:
     *  - **daemon**: a non-daemon looper would keep the host JVM alive after `close()`;
     *  - **`loop()`, not only `prepareMainLooper()`**: extensions post runnables to this looper
     *    (Komga's login flow does), and those callbacks must actually run;
     *  - **before extension loading** (see the call site) and **once per JVM**: `prepareMainLooper()`
     *    throws `IllegalStateException` when `sMainLooper` is already set, so an existing looper —
     *    even one prepared by another [AndroidCompatRuntime] instance — is reused;
     *  - **published before `start()` returns**: construction of the looper happens on the new
     *    thread, so this waits for `getMainLooper() != null` instead of racing it.
     *
     * `android.os.Looper` comes from suwayomi.jar at runtime and is not part of
     * `:android-compile-stubs`, so it is reached through reflection like the rest of AndroidCompat.
     */
    private fun startMainLooper() {
        val looperClass = Class.forName(LOOPER_CLASS)
        val getMainLooper = looperClass.getMethod("getMainLooper")
        if (getMainLooper.invoke(null) != null) return

        val prepareMainLooper = looperClass.getMethod("prepareMainLooper")
        val loop = looperClass.getMethod("loop")
        val failure = AtomicReference<Throwable>()
        val thread = Thread(
            {
                try {
                    prepareMainLooper.invoke(null)
                    loop.invoke(null)
                } catch (t: Throwable) {
                    failure.set(t)
                }
            },
            MAIN_LOOPER_THREAD_NAME,
        )
        thread.isDaemon = true
        thread.start()

        awaitMainLooper(getMainLooper, failure)
    }

    private fun awaitMainLooper(getMainLooper: Method, failure: AtomicReference<Throwable>) {
        val deadline = System.nanoTime() + MAIN_LOOPER_START_TIMEOUT_NANOS
        while (getMainLooper.invoke(null) == null) {
            failure.get()?.let { cause ->
                throw IllegalStateException(
                    "Android main looper thread '$MAIN_LOOPER_THREAD_NAME' failed to start",
                    cause,
                )
            }
            check(System.nanoTime() < deadline) {
                "Android main looper was not published within " +
                    "${MAIN_LOOPER_START_TIMEOUT_NANOS / 1_000_000_000}s " +
                    "(thread '$MAIN_LOOPER_THREAD_NAME')"
            }
            Thread.sleep(1L)
        }
    }

    /**
     * Where the emulated Android filesystem actually ended up. Used by the T7 acceptance run to
     * prove the host did not fall back to a system location: every path must sit under
     * [hostDataDir] when one was supplied.
     */
    fun hostDirectories(): HostDirectories {
        val files = context.filesDir.absolutePath
        val cache = context.cacheDir.absolutePath
        // Android layout: <data>/files -> <data>. `Context.dataDir` is API 24+, and the compile-only
        // stubs deliberately do not include it, so it is derived from filesDir.
        val data = context.filesDir.parentFile?.absolutePath ?: files
        val requested = hostDataDir?.toAbsolutePath()?.normalize()?.toString()
        return HostDirectories(
            requestedRoot = requested,
            filesDir = files,
            cacheDir = cache,
            dataDir = data,
            underRequestedRoot = requested == null ||
                listOf(files, cache, data).all { it.startsWith(requested, ignoreCase = true) },
        )
    }

    private class Ref<T>(override val type: Type) : TypeReference<T>

    data class HostDirectories(
        val requestedRoot: String?,
        val filesDir: String,
        val cacheDir: String,
        val dataDir: String,
        val underRequestedRoot: Boolean,
    ) {
        val report: String
            get() = "hostRoot=${requestedRoot ?: "(platform default)"} hostFilesDir=$filesDir " +
                "hostCacheDir=$cacheDir hostDataDir=$dataDir hostUnderDataDir=$underRequestedRoot"
    }

    companion object {
        /**
         * System property AndroidCompat uses for its root, read by
         * `xyz.nulldev.ts.config.ApplicationRootDirKt.getApplicationRootDir()`.
         */
        const val ANDROID_COMPAT_ROOT_PROPERTY = "suwayomi.tachidesk.config.server.rootDir"

        /** Name of the daemon thread that runs the Android main looper (visible in thread dumps). */
        const val MAIN_LOOPER_THREAD_NAME = "AndroidCompat-MainLooper"

        /** Runtime class of AndroidCompat's `android.os.Looper` (not on the compile classpath). */
        private const val LOOPER_CLASS = "android.os.Looper"

        private const val MAIN_LOOPER_START_TIMEOUT_NANOS = 5_000_000_000L
    }
}
