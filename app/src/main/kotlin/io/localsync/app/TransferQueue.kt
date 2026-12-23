package io.localsync.app

import android.content.Context
import io.localsync.LocalSyncNode
import io.localsync.discovery.DiscoveredDevice
import io.localsync.net.PeerAddr
import io.localsync.send.QuickSender
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

class TransferQueue(
    private val ctx: Context,
    private val db: MessageStore,
    private val node: LocalSyncNode,
    private val lane: (String) -> ExecutorService,
    private val sched: ScheduledExecutorService,
    private val resolve: (String) -> DiscoveredDevice?,
    private val log: (String) -> Unit,
    private val changed: () -> Unit,
    private val onTextDone: () -> Unit = {},
    private val onSendProgress: (String, String, Int, Int, Long, Long) -> Unit = { _, _, _, _, _, _ -> },
    private val onSendEnd: (String) -> Unit = {},
    private val onUntrusted: (String) -> Unit = {}
) {
    private val _tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    val tasks: StateFlow<List<TransferTask>> = _tasks
    private val queued = ConcurrentHashMap.newKeySet<String>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    val live = ConcurrentHashMap<String, Pair<Long, Long>>()

    val stats = ConcurrentHashMap<String, TransferStats>()

    private fun reload() { _tasks.value = db.tasks(); changed() }

    private fun touch(t: TransferTask) = _tasks.update { l -> l.map { if (it.id == t.id) t else it } }

    val liveTasks: StateFlow<List<TransferTask>> = _tasks

    fun recover() {
        for (t in db.tasks()) {
            if (t.state == "pending" || t.state == "transferring") {
                val p = t.copy(state = "pending", updatedAt = System.currentTimeMillis())
                db.saveTask(p)
                schedule(p, maxOf(0L, t.nextAt - System.currentTimeMillis()))
            }
        }
        reload()
    }

    fun enqueueFiles(d: DiscoveredDevice, files: List<File>, relPaths: List<String>?, kind: String = "file", group: String = ""): TransferTask {
        val payload = JSONObject()
            .put("files", JSONArray(files.map { it.absolutePath }))
            .put("rel", JSONArray(relPaths ?: emptyList<String>()))
            .put("addr", d.baseUrl).put("pub", d.pub)
            .put("app", d.app)
            .put("group", group)
        val now = System.currentTimeMillis()
        val t = TransferTask(UUID.randomUUID().toString(), kind, d.deviceId, d.alias, payload.toString(), "pending",
            createdAt = now, updatedAt = now)
        db.saveTask(t)
        reload()
        schedule(t, 0)
        return t
    }

    fun enqueueText(d: DiscoveredDevice, text: String, type: String, msgId: String, group: String = ""): TransferTask {
        val payload = JSONObject().put("text", text).put("type", type).put("addr", d.baseUrl).put("pub", d.pub)
            .put("app", d.app).put("group", group)
        val now = System.currentTimeMillis()
        val t = TransferTask(UUID.randomUUID().toString(), "text", d.deviceId, d.alias, payload.toString(), "pending",
            msgId = msgId, createdAt = now, updatedAt = now)
        db.saveTask(t)
        reload()
        schedule(t, 0)
        return t
    }

    fun retry(id: String) {
        val t = db.tasks().firstOrNull { it.id == id } ?: return
        if (t.state == "transferring") return
        queued.remove(id)
        cancelled.remove(id)
        val p = t.copy(state = "pending", retries = 0, error = null, nextAt = 0, updatedAt = System.currentTimeMillis())
        db.saveTask(p); reload()
        Notifier.cancel(ctx, id)
        schedule(p, 0)
    }

    fun cancel(id: String) {
        cancelled += id
        val t = db.tasks().firstOrNull { it.id == id } ?: return
        if (!t.finished && t.state != "transferring") {
            val c = t.copy(state = "cancelled", updatedAt = System.currentTimeMillis())
            db.saveTask(c); recordSent(c, "cancelled"); cleanup(t)
            if (t.kind == "text" && t.msgId != null) db.setOutgoingState(t.peerId, t.msgId, 2)
        }
        onSendEnd(id)
        reload()
    }

    fun delete(id: String) {
        val t = db.tasks().firstOrNull { it.id == id } ?: return
        if (!t.finished) return
        db.deleteTask(id); cleanup(t); reload()
    }

    fun clearHistory() {
        db.tasks().filter { it.finished }.forEach { cleanup(it) }
        db.clearFinishedTasks(); reload()
    }

    private fun schedule(t: TransferTask, delayMs: Long) {
        if (!queued.add(t.id)) return
        sched.schedule({ lane(t.peerId).execute { try { run(t.id) } finally { queued.remove(t.id) } } },
            delayMs, TimeUnit.MILLISECONDS)
    }

    private fun run(id: String) {
        var t = db.tasks().firstOrNull { it.id == id } ?: return
        if (t.finished || id in cancelled) return
        if (t.kind == "text") return runText(t)
        val p = JSONObject(t.payload)
        val files = p.getJSONArray("files").let { a -> (0 until a.length()).map { File(a.getString(it)) } }
        val rel = p.optJSONArray("rel")?.let { a -> (0 until a.length()).map { a.getString(it) } }?.takeIf { it.size == files.size }
        val missing = files.filter { !it.isFile }
        if (missing.isNotEmpty()) return finish(t, "failed", ERR_MISSING + missing.first().name, retry = false)
        val dev = resolve(t.peerId)
        val addr = dev?.baseUrl ?: p.optString("addr")
        val pub = dev?.pub ?: p.optString("pub").ifEmpty { null }
        val isLocalSend = dev?.isLocalSend == true || p.optString("app") == "localsend" ||
            addr.contains(":53317") || addr.startsWith("https", true)
        t = t.copy(state = "transferring", updatedAt = System.currentTimeMillis()); db.saveTask(t); reload()
        val total = files.sumOf { it.length() }
        var lastUi = 0L
        val sizes = files.map { it.length() }
        val names = files.mapIndexed { i, f -> rel?.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: f.name }
        val fileSent = java.util.concurrent.atomic.AtomicLongArray(files.size)
        val current = java.util.concurrent.atomic.AtomicInteger(0)
        val meter = RateMeter()
        try {
            val r = if (isLocalSend) {
                val lsResult = node.sendFilesLocalSend(addr, files, names) { s, tot ->
                    live[id] = s to tot
                    var acc = 0L
                    var fi = 0
                    while (fi < sizes.size && acc + sizes[fi] <= s) { acc += sizes[fi]; fi++ }
                    if (fi < sizes.size) { fileSent.set(fi, minOf(s - acc, sizes[fi])); current.set(fi) }
                    val now = System.currentTimeMillis()
                    meter.sample(now, s)
                    if (now - lastUi > 300) {
                        lastUi = now
                        val st = TransferStats.of(tot, s, meter.rateBps(), sizes, names, fileSent, current.get())
                        stats[id] = st
                        val up = t.copy(progress = if (tot > 0) s.toFloat() / tot else 0f, updatedAt = now)
                        db.saveTask(up)
                        touch(up)
                        Notifier.progress(ctx, id, t.peerName, s, tot, st.summary())
                        onSendProgress(id, t.peerName, names.size, st.filesDone, s, tot)
                        changed()
                    }
                }
                QuickSender.Result(lsResult.accepted, lsResult.sentBytes)
            } else {
                node.sendFiles(PeerAddr(addr, t.peerId), files, pub, rel, { s, tot ->
                    live[id] = s to tot
                    val now = System.currentTimeMillis()
                    meter.sample(now, s)
                    if (now - lastUi > 300) {
                        lastUi = now
                        val st = TransferStats.of(tot, s, meter.rateBps(), sizes, names, fileSent, current.get())
                        stats[id] = st
                        val up = t.copy(progress = if (tot > 0) s.toFloat() / tot else 0f, updatedAt = now)
                        db.saveTask(up)
                        touch(up)
                        Notifier.progress(ctx, id, t.peerName, s, tot, st.summary())
                        onSendProgress(id, t.peerName, names.size, st.filesDone, s, tot)
                        changed()
                    }
                }, { i, sent -> fileSent.set(i, sent); if (sent < sizes[i]) current.set(i) else if (i == current.get()) current.set(minOf(i + 1, files.size - 1)) })
            }
            if (r.accepted) {
                finish(t.copy(progress = 1f), "succeeded", null, retry = false)
                Notifier.done(ctx, id, t.peerName, S.plural(R.plurals.files_and_size, files.size, files.size, human(total)))
                if (LocalSyncApp.hub.uiVisible)
                    UiState.successDialog.value = UiState.SuccessInfo(
                        S.plural(R.plurals.log_files_sent, files.size, files.size, t.peerName))
                log(S.plural(R.plurals.log_files_sent, files.size, files.size, t.peerName))
            } else {
                finish(t, "failed", ERR_REJECTED, retry = false)
            }
        } catch (e: Exception) {
            finish(t, "failed", e.message ?: e.toString(), retry = true)
        } finally {
            live.remove(id); stats.remove(id); changed()
        }
    }

    private fun runText(t0: TransferTask) {
        val p = JSONObject(t0.payload)
        val msgId = t0.msgId ?: UUID.randomUUID().toString()
        val dev = resolve(t0.peerId)
        val addr = dev?.baseUrl ?: p.optString("addr")
        val pub = dev?.pub ?: p.optString("pub").ifEmpty { null }
        val t = t0.copy(state = "transferring", msgId = msgId, updatedAt = System.currentTimeMillis()); db.saveTask(t); reload()
        val isLocalSend = dev?.isLocalSend == true || p.optString("app") == "localsend" ||
            addr.contains(":53317") || addr.startsWith("https", true)
        try {
            if (isLocalSend) {
                val f = File(ctx.cacheDir, "lstext-$msgId.txt").apply { writeText(p.optString("text")) }
                try {
                    val r = node.sendFilesLocalSend(addr, listOf(f), listOf("text-$msgId.txt")) { _, _ -> }
                    if (r.accepted) {
                        db.setOutgoingState(t.peerId, msgId, 1)
                        finish(t.copy(progress = 1f), "succeeded", null, retry = false)
                        if (LocalSyncApp.hub.uiVisible) UiState.successDialog.value =
                            UiState.SuccessInfo(S(R.string.log_text_delivered, t.peerName), text = p.optString("text"))
                        log(S(R.string.log_text_delivered, t.peerName))
                    } else {
                        db.setOutgoingState(t.peerId, msgId, 2)
                        finish(t, "failed", ERR_REJECTED, retry = false)
                    }
                } finally {
                    f.delete()
                }
            } else {
                val r = node.sendText(PeerAddr(addr, t.peerId), p.optString("text"), p.optString("type", "text"), pub, msgId)
                if (r.delivered) {
                    db.setOutgoingState(t.peerId, msgId, 1)
                    finish(t.copy(progress = 1f), "succeeded", null, retry = false)
                    if (LocalSyncApp.hub.uiVisible) UiState.successDialog.value = UiState.SuccessInfo(
                        if (r.dup) S(R.string.log_text_dup, t.peerName)
                        else if (r.viaFile) S(R.string.log_text_via_file, t.peerName)
                        else S(R.string.log_text_delivered, t.peerName),
                        text = p.optString("text"))
                    log(when { r.dup -> S(R.string.log_text_dup, t.peerName); r.viaFile -> S(R.string.log_text_via_file, t.peerName); else -> S(R.string.log_text_delivered, t.peerName) })
                } else {
                    db.setOutgoingState(t.peerId, msgId, 2)
                    finish(t, "failed", ERR_REJECTED, retry = false)
                }
            }
        } catch (e: Exception) {
            if (t.retries >= BACKOFF.size) db.setOutgoingState(t.peerId, msgId, 2)
            finish(t, "failed", e.message ?: e.toString(), retry = true)
        } finally {
            onTextDone(); changed()
        }
    }

    private fun recordSent(t: TransferTask, state: String) {
        runCatching {
            val p = JSONObject(t.payload)
            val files = p.optJSONArray("files")?.let { a -> (0 until a.length()).map { File(a.getString(it)) } }.orEmpty()
            val result = when (state) { "succeeded" -> "ok"; "cancelled" -> "cancelled"; else -> if (isRejected(t.error)) "rejected" else "failed" }
            val hist = JSONObject().put("files", JSONArray(files.map { it.absolutePath })).put("rel", p.optJSONArray("rel") ?: JSONArray())
            if (t.kind == "text") hist.put("text", p.optString("text")).put("type", p.optString("type", "text"))
            db.insertSent(SentRow(0, t.peerId, t.peerName, t.kind, files.size, files.sumOf { it.length() }, result, hist.toString(),
                System.currentTimeMillis()))
        }
    }

    private fun finish(t: TransferTask, state: String, err: String?, retry: Boolean) {
        val now = System.currentTimeMillis()
        val willRetry = retry && t.retries < BACKOFF.size && t.id !in cancelled && !isUntrusted(err)
        if (state == "failed" && willRetry) {
            val wait = BACKOFF[t.retries]
            val p = t.copy(state = "pending", retries = t.retries + 1, error = err, nextAt = now + wait, updatedAt = now)
            db.saveTask(p); reload()
            Notifier.failed(ctx, t.id, t.peerName, errorText(err), willRetry = true)
            log(S(R.string.log_send_retry, t.peerName, Fmt.interval(wait), errorText(err)))
            schedule(p, wait)
            return
        }
        val f = t.copy(state = state, error = err, updatedAt = now)
        db.saveTask(f)
        recordSent(f, state)
        reload()
        if (state == "failed") {
            Notifier.failed(ctx, t.id, t.peerName, errorText(err), willRetry = false)
            log(S(R.string.log_send_failed, t.peerName, errorText(err)))
            if (isUntrusted(err)) onUntrusted(t.peerId)
        }
        if (state == "succeeded" || state == "cancelled") cleanup(t)
        onSendEnd(t.id)
    }

    private fun cleanup(t: TransferTask) = runCatching {
        val a = JSONObject(t.payload).getJSONArray("files")
        val cache = ctx.cacheDir.absolutePath
        val inUse = db.tasks().filter { it.state != "succeeded" && it.state != "cancelled" && it.id != t.id }.flatMap { o ->
            runCatching { JSONObject(o.payload).optJSONArray("files")?.let { x -> (0 until x.length()).map { x.getString(it) } } }.getOrNull().orEmpty()
        }.toSet()
        for (i in 0 until a.length()) {
            val f = File(a.getString(i))
            if (f.absolutePath.startsWith(cache) && f.absolutePath !in inUse) f.delete()
        }
    }

    companion object {
        val BACKOFF = longArrayOf(30_000, 120_000, 300_000)

        const val ERR_REJECTED = "rejected"
        const val ERR_MISSING = "missing:"
        const val ERR_UNTRUSTED = "untrusted"
        private const val LEGACY_REJECTED = "对方拒绝了接收" // i18n-ok 兼容 0.5.0 写入库的旧错误文本

        fun isRejected(err: String?) = err == ERR_REJECTED || err == LEGACY_REJECTED

        fun isUntrusted(err: String?): Boolean {
            if (err == null) return false
            if (err == ERR_UNTRUSTED) return true
            return err.contains("401") && (err.contains("untrusted") || err.contains("unknown"))
        }

        fun errorText(err: String?): String = when {
            err == null -> ""
            isRejected(err) -> S(R.string.err_rejected)
            isUntrusted(err) -> S(R.string.err_untrusted)
            err.startsWith(ERR_MISSING) -> S(R.string.err_file_missing, err.removePrefix(ERR_MISSING))
            else -> err
        }
    }
}

data class TransferStats(
    val totalBytes: Long, val sentBytes: Long,
    val rateBps: Double,
    val etaMs: Long,
    val currentFileIndex: Int, val currentFileName: String,
    val filesDone: Int, val filesTotal: Int,
    val files: List<Triple<String, Long, Long>>
) {
    fun summary(): String = listOfNotNull(
        if (rateBps > 0) Fmt.rate(rateBps) else null,
        if (etaMs >= 0) S(R.string.eta_remaining, Fmt.eta(etaMs)) else null,
        if (filesTotal > 1) S(R.string.files_progress, filesDone, filesTotal) else null
    ).joinToString(S(R.string.sep_dot))

    companion object {
        fun of(total: Long, sent: Long, rate: Double, sizes: List<Long>, names: List<String>,
               fileSent: java.util.concurrent.atomic.AtomicLongArray, current: Int): TransferStats {
            val per = sizes.indices.map { Triple(names[it], sizes[it], minOf(fileSent.get(it), sizes[it])) }
            val done = per.count { it.third >= it.second }
            val eta = if (rate > 1) ((total - sent).coerceAtLeast(0) / rate * 1000).toLong() else -1L
            val cur = current.coerceIn(0, maxOf(0, sizes.size - 1))
            return TransferStats(total, sent, rate, eta, cur, names.getOrElse(cur) { "" }, done, sizes.size, per)
        }

        fun eta(ms: Long): String = Fmt.eta(ms)
    }
}

class RateMeter(
    private val windowMs: Long = 3_000,
    private val alpha: Double = 0.25,
    private val minGapMs: Long = 120
) {
    private var lastAt = 0L
    private var lastBytes = 0L
    private var started = false
    private var smooth = 0.0
    private var firstAt = 0L
    private var firstBytes = 0L

    @Synchronized
    fun sample(now: Long, bytes: Long) {
        if (!started) {
            started = true; lastAt = now; lastBytes = bytes
            firstAt = now; firstBytes = bytes
            return
        }
        val dt = now - lastAt
        if (dt < minGapMs) return
        val db = bytes - lastBytes
        lastAt = now
        lastBytes = bytes
        if (db < 0) {
            firstAt = now; firstBytes = bytes
            return
        }
        val r = db * 1000.0 / dt
        smooth = if (smooth <= 0) r else smooth + alpha * (r - smooth)
    }

    @Synchronized
    fun rateBps(): Double {
        if (smooth > 0) return smooth
        if (!started) return 0.0
        val dt = lastAt - firstAt
        val db = lastBytes - firstBytes
        if (dt <= 0 || db <= 0) return 0.0
        return db * 1000.0 / dt
    }
}
