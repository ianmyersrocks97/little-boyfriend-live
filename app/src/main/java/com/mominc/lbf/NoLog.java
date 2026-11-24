package com.mominc.lbf;

/**
 * Build-time target for every android.util.Log call inside RootEncoder (see app/build.gradle.kts,
 * NoLogFactory). RootEncoder logs RTMP commands including the stream key, with no off switch.
 * Signatures mirror android.util.Log; all no-ops.
 */
@SuppressWarnings("unused")
public final class NoLog {
  private NoLog() {}
  public static int v(String t, String m) { return 0; }
  public static int v(String t, String m, Throwable e) { return 0; }
  public static int d(String t, String m) { return 0; }
  public static int d(String t, String m, Throwable e) { return 0; }
  public static int i(String t, String m) { return 0; }
  public static int i(String t, String m, Throwable e) { return 0; }
  public static int w(String t, String m) { return 0; }
  public static int w(String t, String m, Throwable e) { return 0; }
  public static int w(String t, Throwable e) { return 0; }
  public static int e(String t, String m) { return 0; }
  public static int e(String t, String m, Throwable e) { return 0; }
  public static int wtf(String t, String m) { return 0; }
  public static int wtf(String t, Throwable e) { return 0; }
  public static int wtf(String t, String m, Throwable e) { return 0; }
  public static int println(int p, String t, String m) { return 0; }
}
