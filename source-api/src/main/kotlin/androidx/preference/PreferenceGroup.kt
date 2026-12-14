package androidx.preference

import android.content.Context

/** JVM build of `androidx.preference.PreferenceGroup`: an ordered list of child preferences. */
open class PreferenceGroup(context: Context) : Preference(context) {

    private val children = mutableListOf<Preference>()

    open fun addPreference(preference: Preference): Boolean {
        children += preference
        return true
    }

    fun removePreference(preference: Preference): Boolean = children.remove(preference)

    fun removeAll() {
        children.clear()
    }

    fun getPreferenceCount(): Int = children.size

    fun getPreference(index: Int): Preference = children[index]

    fun getPreferences(): List<Preference> = children.toList()
}

/** JVM build of `androidx.preference.PreferenceCategory` (a titled group). */
open class PreferenceCategory(context: Context) : PreferenceGroup(context)

/** JVM build of `androidx.preference.PreferenceCategory` with an explicit initial title. */
fun preferenceCategory(context: Context, title: CharSequence): PreferenceCategory =
    PreferenceCategory(context).apply { this.title = title }
