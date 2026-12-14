package eu.kanade.tachiyomi.source

/**
 * JVM counterpart of upstream's `expect class PreferenceScreen` /
 * `actual typealias PreferenceScreen = androidx.preference.PreferenceScreen`.
 *
 * T23: the JVM build now carries a real `androidx.preference` implementation (see
 * `source-api/src/main/kotlin/androidx/preference/`), so this is a typealias exactly like on
 * Android. That matters for extension ABI: extensions are compiled against the Android artifact,
 * where `ConfigurableSource.setupPreferenceScreen` takes an
 * `androidx.preference.PreferenceScreen`. Keeping the alias means the method descriptor matches and
 * the extension's implementation actually overrides the interface method.
 */
typealias PreferenceScreen = androidx.preference.PreferenceScreen
