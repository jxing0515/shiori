package androidx.preference

import android.content.Context

/** JVM build of `androidx.preference.DialogPreference`: text-only dialog metadata. */
abstract class DialogPreference(context: Context) : Preference(context) {
    var dialogTitle: CharSequence? = null
    var dialogMessage: CharSequence? = null
}
