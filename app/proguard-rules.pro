# Keep gomobile bindings & Go Seq runtime
-keep class go.** { *; }
-keep class com.follow.clash.core.** { *; }
-keepclasseswithmembers class * {
    native <methods>;
}

# Keep Gson models
-keep class com.follow.clash.x6d.model.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
