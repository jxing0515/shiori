package android.widget;

/**
 * Compile-time-only signature for `android.widget.EditText`.
 *
 * `androidx.preference.EditTextPreference.OnBindEditTextListener` mentions it in its method
 * signature; the JVM build of `:source-api` needs the symbol at compile time only. At runtime the
 * extension host loads Suwayomi's real (androidcompat) implementation.
 */
public class EditText {
    public EditText() {
    }
}
