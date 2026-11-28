# LenuLane ProGuard/R8 rules.
# Note: OkHttp 4.12 (okhttp3.pro), kotlinx-coroutines 1.8 (coroutines.pro), and
# Android manifest entry points (aapt_rules.txt) ship their own consumer keep rules.

# --- Optional TLS providers referenced by OkHttp ---
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# --- Keep Android entry-point constructors explicitly ---
-keep class net.steampp.wattkit.App { <init>(); }
-keep class net.steampp.wattkit.MainActivity { <init>(); }
-keep class net.steampp.wattkit.vpn.WattVpnService { <init>(); }
