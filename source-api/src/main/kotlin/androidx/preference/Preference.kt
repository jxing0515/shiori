package androidx.preference

import android.content.Context
import android.content.SharedPreferences

/**
 * JVM build of `androidx.preference.Preference` for the extension host (T23).
 *
 * Extensions are compiled against the **Android** `androidx.preference` artifact, so the classes
 * in this package must exist with the same binary names, constructors and method descriptors
 * (extensions call `setKey`, `setTitle`, `setSummary`, `setDefaultValue`, `setVisible`,
 * `setEnabled`, `setOnPreferenceChangeListener`, ...). This is not a UI: it is the data model the
 * host reads after `ConfigurableSource.setupPreferenceScreen(screen)` builds the tree.
 *
 * Deliberate simplicity (documented in `source-api/ABI_MANIFEST.md`):
 *  - no persistence lives here. Extensions persist values in their own
 *    `source_<id>` SharedPreferences inside their change listeners; the host reads/writes that
 *    same `SharedPreferences` so extension code observes real values, never a shadow copy.
 *  - `setSharedPreferences` is kept for extensions that call it explicitly; the host also injects
 *    the source's preferences after `setupPreferenceScreen`.
 */
open class Preference(context: Context) {

    private val contextRef: Context = context

    var key: String? = null
    var title: CharSequence? = null
    var summary: CharSequence? = null
    var defaultValue: Any? = null
    var isVisible: Boolean = true
    var isEnabled: Boolean = true

    private var changeListener: OnPreferenceChangeListener? = null
    private var clickListener: OnPreferenceClickListener? = null
    private var sharedPreferences: SharedPreferences? = null

    fun getContext(): Context = contextRef

    fun setOnPreferenceChangeListener(listener: OnPreferenceChangeListener?) {
        changeListener = listener
    }

    fun setOnPreferenceClickListener(listener: OnPreferenceClickListener?) {
        clickListener = listener
    }

    fun callChangeListener(newValue: Any?): Boolean =
        changeListener?.onPreferenceChange(this, newValue) ?: true

    fun callClickListener(): Boolean = clickListener?.onPreferenceClick(this) ?: false

    fun getSharedPreferences(): SharedPreferences? = sharedPreferences

    fun setSharedPreferences(preferences: SharedPreferences?) {
        sharedPreferences = preferences
    }

    /**
     * Type name of [defaultValue], matching the Android/Suwayomi model. The host uses the concrete
     * preference class instead, this exists for extensions that inspect it.
     */
    fun getDefaultValueType(): String? = defaultValue?.javaClass?.simpleName

    fun interface OnPreferenceChangeListener {
        fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean
    }

    fun interface OnPreferenceClickListener {
        fun onPreferenceClick(preference: Preference): Boolean
    }
}
