# LenuLane ProGuard/R8 rules.

# --- OkHttp & Okio ---
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicinterface.PublicInterface.** { *; }

# --- Keep Android components & VPN service entry points ---
-keep class net.steampp.wattkit.App { *; }
-keep class net.steampp.wattkit.MainActivity { *; }
-keep class net.steampp.wattkit.vpn.WattVpnService { *; }

# --- Kotlin coroutines ---
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
