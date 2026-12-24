# The page calls these through window.OrbitApp.
-keepclassmembers class dev.orbit.remote.RemoteActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
