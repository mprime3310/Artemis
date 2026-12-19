package com.artemis.vcam.xposed

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Modern libXposed (API 101/102) entry point for OpenVCam.
 */
class VirtualCameraModule : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(Log.INFO, TAG, "Loaded in process=${param.processName}")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (!param.isFirstPackage) return
        if (param.packageName == SELF_PACKAGE || param.packageName == "android") return

        log(Log.INFO, TAG, "Installing virtual camera hooks for ${param.packageName}")
        RemoteConfigBridge.init(this)
        Camera2Hook.install(this)
        Camera1Hook.install(this)
    }

    companion object {
        private const val TAG = "OpenVCam"
        private const val SELF_PACKAGE = "com.artemis.vcam"
    }
}
