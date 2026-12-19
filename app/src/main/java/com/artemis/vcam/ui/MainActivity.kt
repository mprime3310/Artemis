package com.artemis.vcam.ui

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.artemis.vcam.ui.components.UpdatePrompt
import com.artemis.vcam.update.ReleaseUpdates
import com.artemis.vcam.store.FramingRepository
import com.artemis.vcam.ui.screen.FramingScreen
import com.artemis.vcam.ui.screen.OnboardingScreen
import com.artemis.vcam.ui.theme.OpenVCamTheme

class MainActivity : ComponentActivity() {

    override fun onResume() {
        super.onResume()
        FramingRepository.setScopeActivityVisible(true)
        preferSmoothUi()
    }

    override fun onPause() {
        FramingRepository.setScopeActivityVisible(false)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    private fun preferSmoothUi() {
        val screen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        val current = screen?.mode ?: return
        val preferred = screen.supportedModes.asSequence()
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxOfOrNull { it.refreshRate } ?: return
        val attributes = window.attributes
        if (preferred >= 60f && attributes.preferredRefreshRate != preferred) {
            // A UI-only hint. Android can override it; it never changes camera or source FPS.
            attributes.preferredRefreshRate = preferred
            window.attributes = attributes
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FramingRepository.ensureInitialized(this)
        enableEdgeToEdge()
        val updates = ReleaseUpdates(applicationContext, lifecycleScope)
        if (savedInstanceState == null) updates.check(manual = false)
        setContent {
            OpenVCamTheme {
                val onboardingCompleted by FramingRepository.onboardingCompleted.collectAsState()
                if (!onboardingCompleted) {
                    OnboardingScreen(
                        onFinish = { FramingRepository.setOnboardingCompleted(true) }
                    )
                } else {
                    FramingScreen(
                        updates = updates,
                        currentLanguage = AppLocaleManager.getCurrentLanguage(this),
                        onSelectLanguage = { lang ->
                            AppLocaleManager.applyLanguage(this, lang)
                        },
                        onReplayOnboarding = {
                            FramingRepository.setOnboardingCompleted(false)
                        }
                    )
                }
                UpdatePrompt(updates)
            }
        }
    }
}
