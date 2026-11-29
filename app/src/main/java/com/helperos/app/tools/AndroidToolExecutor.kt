package com.helperos.app.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.helperos.app.launcher.LauncherRepository
import com.helperos.app.model.ToolCallRequest
import com.helperos.app.model.ToolExecutionResult
import com.helperos.app.service.HelperAccessibilityService
import com.helperos.app.service.HelperNotificationListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AndroidToolExecutor(
    private val context: Context,
    private val launcherRepository: LauncherRepository,
    private val onRequestWriteSettingsRationale: () -> Unit,
    private val onRequestNotificationRationale: () -> Unit,
    private val onRequestAccessibilityRationale: () -> Unit
) {

    fun execute(call: ToolCallRequest): ToolExecutionResult {
        return when (call.name.lowercase().trim()) {
            "open_app" -> openApp(call.args["app"].orEmpty())
            "open_settings" -> openSettings(call.args["screen"].orEmpty())
            "get_time_date" -> ToolExecutionResult(
                executed = true,
                toolName = "get_time_date",
                summary = getFormattedTimeDate(),
                success = true
            )
            "get_battery_status" -> ToolExecutionResult(
                executed = true,
                toolName = "get_battery_status",
                summary = getBatterySummary(),
                success = true
            )
            "get_network_status" -> ToolExecutionResult(
                executed = true,
                toolName = "get_network_status",
                summary = getNetworkSummary(),
                success = true
            )
            "media_control" -> controlMedia(call.args["action"].orEmpty())
            "set_brightness" -> setBrightness(call.args["percent"]?.toIntOrNull())
            "set_volume" -> setVolume(call.args["level"]?.toIntOrNull(), call.args["stream"].orEmpty())
            "open_url" -> openUrl(call.args["url"].orEmpty())
            "run_shortcut" -> runShortcut(call.args["shortcut"].orEmpty())
            "read_notifications" -> readNotifications(call.args["limit"]?.toIntOrNull() ?: 5)
            "clear_notifications" -> clearNotifications()
            "accessibility_nav" -> performAccessibilityNav(call.args["action"].orEmpty())
            else -> ToolExecutionResult(
                executed = false,
                toolName = call.name,
                summary = "Tool ${call.name} is not supported on this device.",
                success = false
            )
        }
    }

    private fun openApp(appQuery: String): ToolExecutionResult {
        val launched = launcherRepository.findAndLaunchByQuery(appQuery)
        return if (launched != null) {
            ToolExecutionResult(true, "open_app", "Opened ${launched.label}.", true)
        } else {
            ToolExecutionResult(true, "open_app", "Could not find an installed app matching '$appQuery'.", false)
        }
    }

    private fun openSettings(screen: String): ToolExecutionResult {
        val action = when (screen.lowercase().trim()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "home", "launcher" -> Settings.ACTION_HOME_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "open_settings", "Opened Android $screen settings.", true)
        } catch (e: Exception) {
            ToolExecutionResult(true, "open_settings", "Unable to open settings: ${e.message}", false)
        }
    }

    private fun controlMedia(action: String): ToolExecutionResult {
        val keyCode = when (action.lowercase().trim()) {
            "play_pause", "play", "pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return ToolExecutionResult(true, "media_control", "Unknown media action '$action'.", false)
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return ToolExecutionResult(true, "media_control", "Sent media command: $action.", true)
    }

    private fun setBrightness(percent: Int?): ToolExecutionResult {
        if (!Settings.System.canWrite(context)) {
            onRequestWriteSettingsRationale()
            return ToolExecutionResult(
                true,
                "set_brightness",
                "Brightness control needs Android Modify System Settings permission. I opened the explanation prompt for you.",
                false
            )
        }
        val clamped = (percent ?: 50).coerceIn(5, 100)
        val brightnessInt = ((clamped / 100f) * 255f).toInt().coerceIn(10, 255)
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightnessInt)
        return ToolExecutionResult(true, "set_brightness", "Screen brightness set to $clamped percent.", true)
    }

    private fun setVolume(level: Int?, stream: String): ToolExecutionResult {
        val clampedPct = (level ?: 50).coerceIn(0, 100)
        val streamType = when (stream.lowercase().trim()) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(streamType)
        val target = ((clampedPct / 100f) * max).toInt().coerceIn(0, max)
        am.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
        val label = when (streamType) {
            AudioManager.STREAM_RING -> "ring"
            AudioManager.STREAM_ALARM -> "alarm"
            else -> "media"
        }
        return ToolExecutionResult(true, "set_volume", "Set $label volume to $clampedPct percent.", true)
    }

    private fun openUrl(url: String): ToolExecutionResult {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return ToolExecutionResult(true, "open_url", "Blocked invalid URL scheme.", false)
        }
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "open_url", "Opened web link in browser.", true)
        } catch (e: Exception) {
            ToolExecutionResult(true, "open_url", "Could not open link: ${e.message}", false)
        }
    }

    private fun runShortcut(shortcut: String): ToolExecutionResult {
        val intent = when (shortcut.lowercase().trim()) {
            "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            "alarm" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            "timer" -> Intent(AlarmClock.ACTION_SHOW_TIMERS)
            "dialer", "phone" -> Intent(Intent.ACTION_DIAL)
            "messages", "sms" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
            "calculator" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
            "contacts" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
            else -> return ToolExecutionResult(true, "run_shortcut", "Unsupported shortcut '$shortcut'.", false)
        }
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "run_shortcut", "Launched $shortcut shortcut.", true)
        } catch (e: Exception) {
            ToolExecutionResult(true, "run_shortcut", "Shortcut failed: ${e.message}", false)
        }
    }

    private fun readNotifications(limit: Int): ToolExecutionResult {
        if (!HelperNotificationListener.isEnabled(context)) {
            onRequestNotificationRationale()
            return ToolExecutionResult(
                true,
                "read_notifications",
                "Notification access is off. Grant Notification Listener access if you want me to read alerts.",
                false
            )
        }
        val list = HelperNotificationListener.getRecent(limit.coerceIn(1, 10))
        if (list.isEmpty()) {
            return ToolExecutionResult(true, "read_notifications", "You have no active notifications right now.", true)
        }
        val summary = list.joinToString("; ") { "${it.appName}: ${it.title} ${it.text}".trim() }
        return ToolExecutionResult(true, "read_notifications", "Active notifications: $summary", true)
    }

    private fun clearNotifications(): ToolExecutionResult {
        if (!HelperNotificationListener.isEnabled(context)) {
            onRequestNotificationRationale()
            return ToolExecutionResult(
                true,
                "clear_notifications",
                "Notification access is off. Please enable Notification Listener first.",
                false
            )
        }
        val ok = HelperNotificationListener.clearAllDismissible()
        return ToolExecutionResult(
            true,
            "clear_notifications",
            if (ok) "Cleared dismissible notifications." else "Could not clear notifications.",
            ok
        )
    }

    private fun performAccessibilityNav(action: String): ToolExecutionResult {
        if (!HelperAccessibilityService.isEnabled(context)) {
            onRequestAccessibilityRationale()
            return ToolExecutionResult(
                true,
                "accessibility_nav",
                "Optional Accessibility Navigation service is not enabled. Only enable it if you want hands-free Back, Home, or Lock Screen commands.",
                false
            )
        }
        val ok = HelperAccessibilityService.performNavigationAction(action)
        return ToolExecutionResult(
            true,
            "accessibility_nav",
            if (ok) "Executed navigation action: $action." else "Navigation action '$action' failed.",
            ok
        )
    }

    fun getFormattedTimeDate(): String {
        val sdf = SimpleDateFormat("EEEE, MMMM d, yyyy 'at' h:mm a", Locale.ENGLISH)
        return sdf.format(Date())
    }

    fun getBatterySummary(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return if (charging) "$pct% (Charging)" else "$pct% (On Battery)"
    }

    fun getNetworkSummary(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return "Offline (no active network)"
        val caps = cm.getNetworkCapabilities(net) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Connected via Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Connected via Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Connected via Ethernet"
            else -> "Connected"
        }
    }

    fun buildTelemetrySummary(): String {
        return "${getFormattedTimeDate()} | Battery ${getBatterySummary()} | Network: ${getNetworkSummary()}"
    }

    fun describePermissionsStatus(micGranted: Boolean): String {
        val writeSettings = Settings.System.canWrite(context)
        val notif = HelperNotificationListener.isEnabled(context)
        val acc = HelperAccessibilityService.isEnabled(context)
        val home = launcherRepository.isDefaultHomeLauncher()
        return """
            Microphone Permission: ${if (micGranted) "Granted" else "Not Granted"}
            Modify System Settings (Brightness): ${if (writeSettings) "Granted" else "Optional / Off"}
            Notification Listener: ${if (notif) "Enabled" else "Optional / Off"}
            Accessibility Navigation: ${if (acc) "Enabled" else "Optional / Off"}
            Default Home Launcher: ${if (home) "HELPER OS Active" else "System Default"}
        """.trimIndent()
    }
}
