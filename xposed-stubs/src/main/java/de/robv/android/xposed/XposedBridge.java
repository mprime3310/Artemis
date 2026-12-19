package de.robv.android.xposed;

import java.lang.reflect.Member;

/** Compile-only stub of the classic Xposed API. */
public final class XposedBridge {
    private XposedBridge() {}

    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) { return null; }
    public static void log(String text) {}
    public static void log(Throwable t) {}
}
