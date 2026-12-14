package androidx.core.net

import android.net.Uri

/**
 * JVM counterpart of `androidx.core.net.toUri` (androidx.core is an Android AAR and cannot be
 * consumed by a plain JVM module). Signature only; the runtime implementation in the host
 * process comes from Suwayomi's androidcompat.
 */
fun String.toUri(): Uri = Uri.parse(this)
