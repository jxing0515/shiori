package androidx.preference

import android.content.Context

/** JVM build of `androidx.preference.TwoStatePreference` (boolean settings). */
open class TwoStatePreference(context: Context) : Preference(context) {

    var isChecked: Boolean = false

    var summaryOn: CharSequence? = null

    var summaryOff: CharSequence? = null

    var disableDependentsState: Boolean = false
}

/** JVM build of `androidx.preference.SwitchPreferenceCompat`. */
open class SwitchPreferenceCompat(context: Context) : TwoStatePreference(context)

/** JVM build of `androidx.preference.CheckBoxPreference`. */
open class CheckBoxPreference(context: Context) : TwoStatePreference(context)
