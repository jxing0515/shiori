package androidx.preference

import android.content.Context

/**
 * JVM build of `androidx.preference.ListPreference` (single choice).
 *
 * [entries] are the labels shown to the user, [entryValues] the persisted values. Extensions set
 * both from `setupPreferenceScreen`; the host renders a dropdown from them and writes the chosen
 * value into the source's SharedPreferences.
 */
open class ListPreference(context: Context) : DialogPreference(context) {

    var entries: Array<CharSequence>? = null

    var entryValues: Array<CharSequence>? = null

    var value: String? = null

    fun findIndexOfValue(value: String?): Int {
        val values = entryValues ?: return -1
        if (value == null) return -1
        return values.indexOfFirst { it.toString() == value }
    }

    fun setValueIndex(index: Int) {
        val values = entryValues
        if (values != null && index in values.indices) {
            value = values[index].toString()
        }
    }
}
