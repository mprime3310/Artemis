package com.artemis.vcam.shim.legacy

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.artemis.vcam.shim.xposed.RemoteConfigBridge

/**
 * Entry point for classic-API Xposed loaders (MochiCloner, VirtualXposed, EdXposed, ...).
 *
 * Declared in assets/xposed_init. Config and media reach the hooked app through OpenVCam's
 * exported content provider instead of libxposed's RemotePreferences/RemoteFile.
 * The module is applied to whichever (cloned) apps you tick for it in the loader.
 */
class LegacyEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == SELF_PACKAGE || lpparam.packageName == "android") return
        if (!lpparam.isFirstApplication) return

        LegacyHook.log("Installing virtual camera hooks for ${lpparam.packageName}")
        RemoteConfigBridge.initLegacy()
        runCatching { LegacyCamera2Hook.install() }
            .onFailure { LegacyHook.log("Camera2 hooks failed: ${it.message}") }
        runCatching { LegacyCamera1Hook.install() }
            .onFailure { LegacyHook.log("Camera1 hooks failed: ${it.message}") }
    }

    private companion object {
        const val SELF_PACKAGE = "com.artemis.vcam"
    }
}
