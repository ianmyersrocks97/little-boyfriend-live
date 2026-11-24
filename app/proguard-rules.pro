# Stream-key hygiene: RootEncoder logs RTMP commands (incl. the stream key) via android.util.Log
# with no off switch. Strip ALL Log calls from release bytecode, library code included.
-assumenosideeffects class android.util.Log {
  public static boolean isLoggable(java.lang.String, int);
  public static int v(...);
  public static int d(...);
  public static int i(...);
  public static int w(...);
  public static int e(...);
  public static int wtf(...);
  public static int println(...);
}
# Don't rename/remove RootEncoder (Camera2/MediaCodec callbacks); still optimized, so Log calls go.
-keep,allowoptimization class com.pedro.** { *; }
-dontwarn com.pedro.**
-keep class com.mominc.lbf.NoLog { *; }
# JNI: native method names are resolved by class + method name
-keep class com.mominc.lbf.NativeTransposer { native <methods>; }
# ONNX Runtime JNI looks up its Java classes by name
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
