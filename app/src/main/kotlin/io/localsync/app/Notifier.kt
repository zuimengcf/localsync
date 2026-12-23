package io.localsync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object Notifier {
    const val CH_TRANSFER = "transfer"
    const val CH_INCOMING = "incoming"
    const val EXTRA_TAB = "tab"
    const val EXTRA_RETRY = "retryTask"
    private const val ID_BASE_TASK = 1000
    private const val ID_BASE_LIVE = 90_000
    @Volatile private var nextId = 100

    private fun nm(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH_TRANSFER, S(R.string.ch_transfer), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
            })
            nm.createNotificationChannel(NotificationChannel(CH_INCOMING, S(R.string.ch_incoming), NotificationManager.IMPORTANCE_HIGH))
        }
        return nm
    }

    fun relabelChannels(ctx: Context) = safe {
        nm(ctx)
        if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(SyncService.CH, S(R.string.ch_sync), NotificationManager.IMPORTANCE_LOW))
    }

    private fun enabled() = runCatching { LocalSyncApp.settings[SettingsRegistry.notify] }.getOrDefault(true)

    private fun builder(ctx: Context, ch: String): Notification.Builder =
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else Notification.Builder(ctx)

    private fun open(ctx: Context, req: Int, tab: String, retry: String? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_TAB, tab)
        if (retry != null) i.putExtra(EXTRA_RETRY, retry).setAction("retry:$retry")
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun safe(block: () -> Unit) { runCatching(block) }

    private fun gated(block: () -> Unit) { if (enabled()) runCatching(block) }

    private fun taskId(id: String) = ID_BASE_TASK + (id.hashCode() and 0xffff)

    private val notifIds = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val notifIdSeq = java.util.concurrent.atomic.AtomicInteger(0)

    private fun stableId(key: String): Int = notifIds.getOrPut(key) {
        ID_BASE_LIVE + (notifIdSeq.incrementAndGet() and 0x3fff)
    }

    fun cancelProgress(ctx: Context, key: String) = safe {
        val id = notifIds.remove(key) ?: return@safe
        nm(ctx).cancel(id)
    }

    fun progress(ctx: Context, taskId: String, peer: String, sent: Long, total: Long, detail: String = "") = gated {
        val pct = if (total > 0) (sent * 100 / total).toInt() else 0
        val n = builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(S(R.string.notif_sending_to, peer))
            .setContentText(S(R.string.bytes_of, human(sent), human(total)) + if (detail.isNotEmpty()) S(R.string.sep_dot) + detail else "")
            .setProgress(100, pct, total <= 0)
            .apply { if (Build.VERSION.SDK_INT >= 36) setStyle(android.app.Notification.ProgressStyle()) }
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open(ctx, 10, "send"))
            .build()
        nm(ctx).notify(taskId(taskId), n)
    }

    fun progressReceive(ctx: Context, sessionKey: String, from: String, received: Long, total: Long, detail: String = "") = gated {
        val pct = if (total > 0) (received * 100 / total).toInt() else 0
        val n = builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(S(R.string.notif_receiving_from, from))
            .setContentText(S(R.string.bytes_of, human(received), human(total)) + if (detail.isNotEmpty()) S(R.string.sep_dot) + detail else "")
            .setProgress(100, pct, total <= 0)
            .apply { if (Build.VERSION.SDK_INT >= 36) setStyle(android.app.Notification.ProgressStyle()) }
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open(ctx, 30, "receive"))
            .build()
        nm(ctx).notify(stableId(sessionKey), n)
    }

    fun done(ctx: Context, taskId: String, peer: String, what: String) = gated {
        val n = builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(S(R.string.notif_sent_to, peer)).setContentText(what)
            .setAutoCancel(true).setContentIntent(open(ctx, 11, "send"))
            .build()
        nm(ctx).notify(taskId(taskId), n)
    }

    fun failed(ctx: Context, taskId: String, peer: String, reason: String, willRetry: Boolean) = gated {
        val retry = open(ctx, taskId(taskId), "send", taskId)
        @Suppress("DEPRECATION")
        val b = builder(ctx, CH_TRANSFER)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(S(R.string.notif_send_failed, peer))
            .setContentText(reason.take(200) + if (willRetry) S(R.string.notif_will_retry) else "")
            .setAutoCancel(true).setContentIntent(open(ctx, 12, "send"))
            .addAction(Notification.Action.Builder(null, S(R.string.action_retry), retry).build())
        nm(ctx).notify(taskId(taskId), b.build())
    }

    fun cancel(ctx: Context, taskId: String) = safe { nm(ctx).cancel(taskId(taskId)) }

    fun received(ctx: Context, from: String, count: Int, bytes: Long) = gated {
        if (LocalSyncApp.hub.uiVisible) return@gated
        val n = builder(ctx, CH_INCOMING)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(S.plural(R.plurals.notif_received_files, count, from, count))
            .setContentText(human(bytes))
            .setAutoCancel(true).setContentIntent(open(ctx, 20, "receive"))
            .build()
        nm(ctx).notify(200, n)
    }

    fun offer(ctx: Context, from: String, desc: String) = gated {
        if (LocalSyncApp.hub.uiVisible) return@gated
        val n = builder(ctx, CH_INCOMING)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(S(R.string.notif_offer_title, from, desc))
            .setContentText(S(R.string.notif_offer_text))
            .setAutoCancel(true).setTimeoutAfterCompat(60_000)
            .setContentIntent(open(ctx, 21, "receive"))
            .build()
        nm(ctx).notify(201, n)
    }

    fun pairing(ctx: Context, from: String, code: String) = gated {
        if (LocalSyncApp.hub.uiVisible) return@gated
        val p = open(ctx, 22, "sync")
        @Suppress("DEPRECATION")
        val n = builder(ctx, CH_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(S(R.string.notif_pair_title, from))
            .setContentText(S(R.string.notif_pair_text, code))
            .setAutoCancel(true).setContentIntent(p)
            .addAction(Notification.Action.Builder(null, S(R.string.action_view), p).build())
            .build()
        nm(ctx).notify(202, n)
    }

    fun message(ctx: Context, from: String, text: String) = gated {
        if (LocalSyncApp.hub.uiVisible) return@gated
        val n = builder(ctx, CH_INCOMING)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(S(R.string.notif_text_from, from))
            .setContentText(text.take(200))
            .setStyle(Notification.BigTextStyle().bigText(text.take(2000)))
            .setContentIntent(open(ctx, 23, "receive"))
            .setAutoCancel(true)
            .build()
        nm(ctx).notify(nextId++, n)
    }

    private fun Notification.Builder.setTimeoutAfterCompat(ms: Long): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) setTimeoutAfter(ms) else this
}
