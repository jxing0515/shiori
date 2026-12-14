package androidx.preference

import android.content.Context
import android.widget.EditText

/** JVM build of `androidx.preference.EditTextPreference` (free-form text). */
open class EditTextPreference(context: Context) : DialogPreference(context) {

    var text: String? = null

    private var onBindEditTextListener: OnBindEditTextListener? = null

    fun getOnBindEditTextListener(): OnBindEditTextListener? = onBindEditTextListener

    fun setOnBindEditTextListener(listener: OnBindEditTextListener?) {
        onBindEditTextListener = listener
    }

    /** Present for ABI parity; the host never opens an Android dialog. */
    fun interface OnBindEditTextListener {
        fun onBindEditText(editText: EditText)
    }
}

/** JVM build of `androidx.preference.MultiSelectListPreference` (set of values). */
open class MultiSelectListPreference(context: Context) : DialogPreference(context) {

    var entries: Array<CharSequence>? = null

    var entryValues: Array<CharSequence>? = null

    var values: Set<String>? = null

    fun findIndexOfValue(value: String?): Int {
        val entryValues = entryValues ?: return -1
        if (value == null) return -1
        return entryValues.indexOfFirst { it.toString() == value }
    }
}
