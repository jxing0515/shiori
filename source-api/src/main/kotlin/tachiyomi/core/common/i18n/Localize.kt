package tachiyomi.core.common.i18n

import android.content.Context
import dev.icerock.moko.resources.StringResource

/**
 * JVM counterpart of upstream `tachiyomi.core.common.i18n.Localize.kt`.
 *
 * Upstream resolves through moko-resources + `android.content.Context`. The desktop build
 * has no Android resources yet (ADR-0001 R1), so the JVM version returns the resource key.
 * Call sites (EH metadata info pairs) keep compiling and running; the strings are wired in
 * the i18n milestone without touching this API surface.
 */
fun Context.stringResource(resource: StringResource): String = resource.resourceKey

fun Context.stringResource(resource: StringResource, vararg args: Any): String =
    resource.resourceKey.format(*args)
