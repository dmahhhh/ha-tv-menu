# Accessibility service is referenced from the manifest (kept automatically).
# Strip verbose/debug logging in release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Paho MQTT loads its logger and network modules reflectively.
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-dontwarn org.eclipse.paho.**
