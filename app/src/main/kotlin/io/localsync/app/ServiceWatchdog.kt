package io.localsync.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

object ServiceWatchdog {
    private const val REQ = 0x5EC1
    private const val INTERVAL_MS = 15 * 60_000L

    fun arm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(ctx) ?: return
        val at = SystemClock.elapsedRealtime() + INTERVAL_MS
        val ok = runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            true
        }.getOrDefault(false)
        if (!ok) runCatching { am.set(AlarmManager.ELAPSED_REALTIME, at, pi) }
    }

    fun disarm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        pending(ctx)?.let { runCatching { am.cancel(it) } }
    }

    private fun pending(ctx: Context): PendingIntent? {
        val i = Intent(ctx, WatchdogReceiver::class.java).setAction(WatchdogReceiver.ACTION_TICK)
        return PendingIntent.getBroadcast(
            ctx, REQ, i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun shouldKeepAlive(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("localsync", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("onboarded", false)) return false
        if (prefs.getBoolean("userStopped", false)) return false
        return prefs.getBoolean("serviceWasUp", false) ||
                runCatching { LocalSyncApp.settings[SettingsRegistry.autoStart] }.getOrDefault(false)
    }
}
