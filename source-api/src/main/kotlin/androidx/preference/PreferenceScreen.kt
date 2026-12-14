package androidx.preference

import android.content.Context

/**
 * JVM build of `androidx.preference.PreferenceScreen` (T23).
 *
 * Extensions call `screen.addPreference(...)` in `ConfigurableSource.setupPreferenceScreen`; the
 * host then walks [preferences] and serialises it into IPC DTOs. No Android view is involved.
 */
open class PreferenceScreen(context: Context) : PreferenceGroup(context)
