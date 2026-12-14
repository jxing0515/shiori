package eu.kanade.tachiyomi.util

import rx.Observable
import tachiyomi.core.common.util.lang.awaitSingle as coreAwaitSingle

/**
 * JVM counterpart of upstream `expect suspend fun <T> Observable<T>.awaitSingle()`.
 * The Android actual delegates to `:core:common`; the JVM build has that same helper.
 */
suspend fun <T> Observable<T>.awaitSingle(): T = coreAwaitSingle()
