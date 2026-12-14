package android.content;

import java.io.File;

/** Compile-time signature of Android's Context (see module README header). */
public class Context {
    public static final int MODE_PRIVATE = 0;
    public static final int MODE_WORLD_READABLE = 1;
    public static final int MODE_WORLD_WRITEABLE = 2;

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return null;
    }

    public File getFilesDir() {
        return new File(".");
    }

    public File getCacheDir() {
        return new File(".");
    }

    public Context getApplicationContext() {
        return this;
    }
}
