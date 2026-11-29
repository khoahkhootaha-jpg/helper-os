package com.helperos.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

class HelperAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately unused: HELPER never reads screen content or captures UI text.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: HelperAccessibilityService? = null

        fun isEnabled(context: Context): Boolean {
            val cn = ComponentName(context, HelperAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { it.equals(cn.flattenToString(), ignoreCase = true) }
        }

        fun performNavigationAction(action: String): Boolean {
            val svc = instance ?: return false
            val globalCode = when (action.lowercase().trim()) {
                "home" -> GLOBAL_ACTION_HOME
                "back" -> GLOBAL_ACTION_BACK
                "recents" -> GLOBAL_ACTION_RECENTS
                "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
                else -> return false
            }
            return svc.performGlobalAction(globalCode)
        }
    }
}
