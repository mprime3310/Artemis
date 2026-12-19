package de.robv.android.xposed;

import java.lang.reflect.Member;
import de.robv.android.xposed.callbacks.XCallback;

/** Compile-only stub of the classic Xposed API. */
public abstract class XC_MethodHook extends XCallback {
    public XC_MethodHook() {}
    public XC_MethodHook(int priority) {}

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}

    public static class MethodHookParam extends XCallback.Param {
        public Member method;
        public Object thisObject;
        public Object[] args;

        public Object getResult() { return null; }
        public void setResult(Object result) {}
        public Throwable getThrowable() { return null; }
        public boolean hasThrowable() { return false; }
        public void setThrowable(Throwable throwable) {}
        public Object getResultOrThrowable() throws Throwable { return null; }
        public Object getObjectExtra(String key) { return null; }
        public void setObjectExtra(String key, Object value) {}
    }

    public class Unhook {
        public Member getHookedMethod() { return null; }
        public void unhook() {}
    }
}
