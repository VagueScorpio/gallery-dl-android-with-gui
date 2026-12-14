# ProGuard / R8 rules for GalleryDL Android

# Keep Kotlin callback interface invoked from Python via Chaquopy
-keep interface com.gallerydl.android.engine.DownloadProgressListener { *; }
-keep class * implements com.gallerydl.android.engine.DownloadProgressListener {
    public *;
}

# Chaquopy Java-Python bridge classes
-keep class com.chaquo.python.** { *; }
