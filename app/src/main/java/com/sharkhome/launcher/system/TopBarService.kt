package com.sharkhome.launcher.system

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Empty accessibility service. Its only job is to be the context that may add TYPE_ACCESSIBILITY_OVERLAY windows, which are
 * drawn above BYD's status bar (a normal overlay is drawn underneath it and gets hidden).
 */
class TopBarService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: android.content.Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    companion object {
        @Volatile var instance: TopBarService? = null
    }
}
