-keep class com.tencent.wechat.alita.** { *; }
-keep class com.tencent.mars.** { *; }
-keep class com.tencent.mm.** { *; }
-keep class com.tencent.wechatkids.** { *; }
-keep class com.tencent.bugly.** { *; }
-keep class com.google.protobuf.** { *; }

-keep class a5.** { *; }
-keep class b6.** { *; }
-keep class g3.** { *; }
-keep class g5.** { *; }
-keep class j4.** { *; }
-keep class m3.** { *; }
-keep class m4.** { *; }
-keep class t0.** { *; }
-keep class i4.** { *; }
-keep class e6.** { *; }
-keep class h4.** { *; }
-keep class k4.** { *; }
-keep class e5.** { *; }
-keep class w4.** { *; }
-keep class s5.** { *; }
-keep class f5.** { *; }
-keep class l2.** { *; }
-keep class t4.** { *; }
-keep class v4.** { *; }
-keep class n7.** { *; }
-keep class f7.** { *; }
-keep class l7.** { *; }
-keep class z6.** { *; }
-keep class o3.** { *; }
-keep class x2.** { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}

-keep class com.hack.wxce.spoof.BuildSpoofer { *; }
-keep class com.hack.wxce.spoof.WatchProfile { *; }
-keep class com.hack.wxce.spoof.WatchProfile$Device { *; }
-keep class com.hack.wxce.spoof.KernelEnv { *; }
-keep class com.hack.wxce.spoof.SignatureStore { *; }
-keepclassmembers enum * { *; }

-keep, includedescriptorclasses class com.google.wear.input.WearHapticFeedbackConstants { *; }
-keepclassmembers class com.google.wear.input.WearHapticFeedbackConstants { *; }

-dontwarn com.tencent.tinker.**
-dontwarn com.tencent.bugly.**
-dontwarn com.tencent.mars.**
-dontwarn com.tencent.mm.**
-dontwarn com.google.protobuf.**
-dontwarn i4.**
-dontwarn **
-ignorewarnings
