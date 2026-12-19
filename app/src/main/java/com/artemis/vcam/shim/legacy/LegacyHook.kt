package com.artemis.vcam.shim.legacy

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member

/** Thin helpers over the classic Xposed API (de.robv.android.xposed), used by loaders such as MochiCloner. */
internal object LegacyHook {
    fun before(method: Member, block: (XC_MethodHook.MethodHookParam) -> Unit) {
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) = block(param)
        })
    }

    fun after(method: Member, block: (XC_MethodHook.MethodHookParam) -> Unit) {
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) = block(param)
        })
    }

    fun around(
        method: Member,
        before: (XC_MethodHook.MethodHookParam) -> Unit,
        after: (XC_MethodHook.MethodHookParam) -> Unit
    ) {
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) = before(param)
            override fun afterHookedMethod(param: MethodHookParam) = after(param)
        })
    }

    fun log(msg: String) = XposedBridge.log("OpenVCam-Legacy: $msg")
}
