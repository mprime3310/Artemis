package com.artemis.vcam.startup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.artemis.vcam.diagnostics.DiagnosticExporter
import com.artemis.vcam.store.FramingRepository

/**
 * Optionally restores OpenVCam's framing state and Keep-Alive service after device reboot.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            return
        }

        // Wait until credential-encrypted storage is unlocked before reading app prefs
        val um = context.getSystemService(UserManager::class.java)
        if (um != null && !um.isUserUnlocked) {
            Log.i(TAG, "User still locked on $action; waiting for BOOT_COMPLETED")
            return
        }

        runCatching {
            FramingRepository.ensureInitialized(context)
            val autoStart = FramingRepository.autoStartOnBoot.value
            val keepAliveEnabled = FramingRepository.keepAliveEnabled.value
            DiagnosticExporter.record(
                TAG,
                "Received $action: autoStart=$autoStart keepAlive=$keepAliveEnabled"
            )
            if (autoStart && keepAliveEnabled) {
                CoreKeepAliveService.start(context)
            }
        }.onFailure {
            Log.w(TAG, "Boot initialization failed: ${it.message}")
            DiagnosticExporter.record(TAG, "Boot init error: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "OpenVCam-Boot"
    }
}
