package io.localsync.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != Intent.ACTION_USER_UNLOCKED
        ) return
        val prefs = context.getSharedPreferences("localsync", Context.MODE_PRIVATE)
        val onboardingDone = prefs.contains("onboarded")
        if (!onboardingDone) return
        val autoStart = LocalSyncApp.settings[SettingsRegistry.autoStart]
        if (autoStart || prefs.getBoolean("serviceWasUp", false)) {
            SyncService.start(context)
        }
        if (ServiceWatchdog.shouldKeepAlive(context)) ServiceWatchdog.arm(context)
    }
}
