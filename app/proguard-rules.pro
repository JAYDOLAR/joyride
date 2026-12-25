# The WebRTC AAR ships without consumer rules. Its native library looks up
# these callbacks, their declaring classes and their parameter types by name.
-keepclasseswithmembers,includedescriptorclasses class org.webrtc.** {
    @org.webrtc.CalledByNative *;
}
-keepclasseswithmembers,includedescriptorclasses class org.jni_zero.** {
    @org.jni_zero.CalledByNative *;
}
-keep class com.google.genai.** { *; }

# google-auth-library-oauth2-http references optional SLF4J APIs not bundled on Android.
-dontwarn org.slf4j.ILoggerFactory
-dontwarn org.slf4j.Logger
-dontwarn org.slf4j.LoggerFactory
-dontwarn org.slf4j.MDC
-dontwarn org.slf4j.event.Level
-dontwarn org.slf4j.helpers.NOPLogger
-dontwarn org.slf4j.spi.LoggingEventBuilder
