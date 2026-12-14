package android.net;

/**
 * Compile-time signature of Android's Uri. Mirrors only what the ported source-api files use.
 * Never packaged for runtime; Suwayomi's androidcompat supplies the real class in the host.
 */
public class Uri {
    private String value;

    public static Uri parse(String value) {
        Uri uri = new Uri();
        uri.value = value;
        return uri;
    }

    public static Uri fromFile(java.io.File file) {
        return parse(file.getPath());
    }

    public String getHost() {
        return null;
    }

    public String getPath() {
        return null;
    }

    public String getQuery() {
        return null;
    }

    public java.util.List<String> getPathSegments() {
        return new java.util.ArrayList<>();
    }

    public Builder buildUpon() {
        return new Builder();
    }

    @Override
    public String toString() {
        return value == null ? "" : value;
    }

    public static class Builder {
        public Builder appendPath(String path) {
            return this;
        }

        public Builder appendQueryParameter(String key, String value) {
            return this;
        }

        public Uri build() {
            return new Uri();
        }

        @Override
        public String toString() {
            return "";
        }
    }
}
