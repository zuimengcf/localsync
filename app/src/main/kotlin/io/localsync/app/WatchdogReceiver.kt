package io.localsync.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TICK) return
        if (!ServiceWatchdog.shouldKeepAlive(context)) {
            ServiceWatchdog.disarm(context)
            return
        }
        runCatching { SyncService.start(context) }
        ServiceWatchdog.arm(context)
    }

    companion object {
        const val ACTION_TICK = "io.localsync.app.WATCHDOG_TICK"
    }
}