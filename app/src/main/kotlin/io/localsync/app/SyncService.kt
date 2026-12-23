package io.localsync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi

class SyncService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = runCatching { getSystemService(NotificationManager::class.java) }.getOrNull()
        if (Build.VERSION.SDK_INT >= 26 && nm != null) runCatching {
            nm.createNotificationChannel(
                NotificationChannel(CH, S(R.string.ch_sync), NotificationManager.IMPORTANCE_LOW)
            )
        }
        runCatching { enterForeground(buildNotification(false)) }
            .onFailure { android.util.Log.w("localsync", "enterForeground failed", it) }
        runCatching {
            @Suppress("DEPRECATION")
            wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "localsync").apply { setReferenceCounted(false); acquire() }
        }
        runCatching {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localsync:service").apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
        runCatching { LocalSyncApp.hub.start() }
            .onFailure { android.util.Log.w("localsync", "hub.start failed in service", it) }
    }

    /**
     *
     * `IllegalArgumentException: foregroundServiceType 0x1 is not a subset of 0x10`，
     *
     *
     */
    private fun enterForeground(n: Notification) {
        if (Build.VERSION.SDK_INT < 29) {
            runCatching { startForeground(NOTIFY_ID, n) }
            return
        }
        val declared = declaredServiceTypes()
        val want = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val type = if (declared == 0) want
        else if (declared and want != 0) want
        else declared
        runCatching { startForeground(NOTIFY_ID, n, type) }
            .onFailure { e ->
                android.util.Log.w("localsync", "startForeground(type=$type) failed, retry bare", e)
                runCatching { startForeground(NOTIFY_ID, n) }
            }
    }

    private fun declaredServiceTypes(): Int = runCatching {
        @Suppress("DEPRECATION")
        val pi = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SERVICES)
        @Suppress("DEPRECATION")
        pi.services?.firstOrNull { it.name == SyncService::class.java.name }?.foregroundServiceType ?: 0
    }.getOrDefault(0)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                paused = true
                LocalSyncApp.hub.stop()
                postNotification(true)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                paused = false
                prefs().edit().putBoolean("userStopped", false).apply()
                ServiceWatchdog.arm(this)
                LocalSyncApp.hub.start()
                postNotification(false)
                return START_STICKY
            }
            ACTION_STOP -> {
                LocalSyncApp.hub.stop()
                prefs().edit().putBoolean("userStopped", true).apply()
                ServiceWatchdog.disarm(this)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        paused = false
        prefs().edit().putBoolean("userStopped", false).putBoolean("serviceWasUp", true).apply()
        ServiceWatchdog.arm(this)
        LocalSyncApp.hub.start()
        postNotification(false)
        return START_STICKY
    }

    private fun prefs() = getSharedPreferences("localsync", Context.MODE_PRIVATE)

    override fun onTimeout(startId: Int) {
        paused = false
        runCatching { LocalSyncApp.hub.start() }
        enterForeground(buildNotification(false))
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        paused = false
        runCatching { LocalSyncApp.hub.start() }
        enterForeground(buildNotification(false))
    }

    private fun buildNotification(paused: Boolean): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pausePi = PendingIntent.getService(this, 1, Intent(this, SyncService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val resumePi = PendingIntent.getService(this, 2, Intent(this, SyncService::class.java).setAction(ACTION_RESUME),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopPi = PendingIntent.getService(this, 3, Intent(this, SyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        @Suppress("DEPRECATION")
        return (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(S(R.string.service_title))
            .setContentText(S(if (paused) R.string.service_paused else R.string.service_text))
            .setContentIntent(pi)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, S(if (paused) R.string.action_resume else R.string.action_pause),
                if (paused) resumePi else pausePi).build())
            .addAction(Notification.Action.Builder(null, S(R.string.stop_and_exit_short), stopPi).build())
            .build()
    }

    private fun postNotification(paused: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, buildNotification(paused))
    }

    override fun onDestroy() {
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val CH = "sync"
        const val NOTIFY_ID = 1
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"

        fun start(ctx: Context) {
            val i = Intent(ctx, SyncService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}