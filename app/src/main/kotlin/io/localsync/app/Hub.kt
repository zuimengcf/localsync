package io.localsync.app

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import io.localsync.LocalSyncNode
import io.localsync.android.NsdDiscovery
import io.localsync.android.SqliteSyncStore
import io.localsync.crypto.PendingPairing
import io.localsync.discovery.DiscoveredDevice
import io.localsync.discovery.MulticastDiscovery
import io.localsync.discovery.SubnetScanner
import io.localsync.net.KernelProfile
import io.localsync.files.FolderCollection
import io.localsync.files.FolderSpec
import io.localsync.net.PeerAddr
import io.localsync.send.IncomingMessage
import io.localsync.send.IncomingOffer
import java.util.UUID
import java.util.concurrent.ExecutorService
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class Hub(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("localsync", Context.MODE_PRIVATE)
    val settings: SettingsRepository = LocalSyncApp.settings
    private val legacyInstall = !prefs.contains("onboarded") &&
            (prefs.all.keys.any { it != "settingsMigrated" } || settings.values.value.keys.any { it != SettingsRegistry.language.key } ||
                    ctx.getDatabasePath("localsync.db").exists())
    val profile: KernelProfile = KernelProfile.LOCALSYNC
    private val syncStore = SqliteSyncStore(ctx, profile.dbName)
    val keys = io.localsync.android.KeystoreKeyProvider(syncStore, alias = profile.keyAlias, logger = { m, e -> Log.w(TAG, m, e) })
    val node: LocalSyncNode = LocalSyncNode(
        syncStore,
        settings[SettingsRegistry.deviceName].ifEmpty { Build.MODEL ?: "Android" },
        logger = { m, e -> Log.w(TAG, m, e) },
        keyProvider = keys,
        profile = profile
    )
    private val sched = Executors.newSingleThreadScheduledExecutor { Thread(it, "localsync-sched").apply { isDaemon = true } }
    private val scanIo = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "localsync-scan-io").apply { isDaemon = true }
    }
    private val lanes: Array<ExecutorService> = Array(LANES) { i ->
        Executors.newSingleThreadExecutor { Thread(it, "localsync-lane-$i").apply { isDaemon = true } }
    }
    private fun lane(key: String): ExecutorService = lanes[(key.hashCode() and 0x7fffffff) % LANES]
    private val started = AtomicBoolean(false)
    private val syncing = AtomicBoolean(false)
    private val busy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val messages = MessageStore(ctx)
    private val _chat = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chat: StateFlow<List<ChatMessage>> = _chat

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val _tick = MutableStateFlow(0L)
    val tick: StateFlow<Long> = _tick

    @Volatile
    var uiVisible = false
        set(v) {
            val wasHidden = !field
            field = v; applyRate()
            if (v && wasHidden && started.get()) {
                if (asleep) wake() else { touch(); sched.execute { syncAllNow(auto = true) } }
            }
        }

    data class NetInfo(val kind: String, val ssid: String?, val ip: String?) {
        /** kind: wifi / eth / other / none */
        fun describe(): String {
            val base = when (kind) {
                "wifi" -> if (ssid != null) S(R.string.net_wifi_named, ssid) else S(R.string.net_wifi)
                "eth" -> S(R.string.net_ethernet)
                "other" -> S(R.string.net_other)
                else -> S(R.string.net_none)
            }
            return if (ip != null && kind != "none") S(R.string.net_with_ip, base, ip) else base
        }
    }
    private val _network = MutableStateFlow<NetInfo?>(null)
    val network: StateFlow<NetInfo?> = _network

    private val _scanning = MutableStateFlow<Boolean?>(null)
    val scanning: StateFlow<Boolean?> = _scanning
    private val scanWindowMs = 8_000L

    class OfferRequest(val offer: IncomingOffer, val answer: (Boolean) -> Unit)

    private val _offers = MutableStateFlow<List<OfferRequest>>(emptyList())
    val offers: StateFlow<List<OfferRequest>> = _offers

    private val _pairings = MutableStateFlow<List<PendingPairing>>(emptyList())
    val pairings: StateFlow<List<PendingPairing>> = _pairings

    private val _received = MutableStateFlow<List<ReceivedRow>>(emptyList())
    val received: StateFlow<List<ReceivedRow>> = _received
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread

    val queue = TransferQueue(ctx, messages, node, { lane(it) }, sched, { id -> device(id) }, { addLog(it) }, { changed() }, { reloadChat() },
        onSendProgress = { id, peer, files, done, bytes, tot -> onSendProgress(id, peer, files, done, bytes, tot) },
        onSendEnd = { id -> onSendEnd(id) },
        onUntrusted = { peerId -> noteUntrusted(peerId) })

    data class UntrustedPeer(val deviceId: String, val baseUrl: String?, val alias: String)
    private val _untrusted = MutableStateFlow<UntrustedPeer?>(null)
    val untrusted: StateFlow<UntrustedPeer?> = _untrusted

    fun noteUntrusted(peerId: String, baseUrl: String? = null) {
        val alias = runCatching { peerLabel(peerId) }.getOrDefault(peerId.take(8))
        val url = baseUrl ?: runCatching { node.discovery?.get(peerId)?.baseUrl }.getOrNull()
            ?: runCatching { knownDevices().firstOrNull { it.id == peerId }?.addr }.getOrNull()
        _untrusted.value = UntrustedPeer(peerId, url, alias)
    }

    fun clearUntrusted() { _untrusted.value = null }

    fun repairUntrusted() {
        val u = _untrusted.value ?: return
        val url = u.baseUrl
        if (url == null) {
            UiState.toast.value = S(R.string.peer_untouched_no_addr, u.alias)
            return
        }
        lane(u.deviceId).execute {
            runCatching { node.unpair(u.deviceId); forgetKnown(u.deviceId) }
            _untrusted.value = null
            changed()
        }
        pair(url)
        addLog(S(R.string.log_repair_started, u.alias))
    }


    private val media = io.localsync.media.MediaServer(
        roots = { mediaRoots() },
        token = { settings[SettingsRegistry.mediaToken].trim() },
        idleMinutes = { settings[SettingsRegistry.mediaIdleMin] },
        logger = { m, e -> Log.w(TAG, m, e) },
        onIdleStop = { sched.execute { stopMedia(silent = true) } },
        selfApp = { selfAppInfo() },
        onUpload = { req -> acceptWebUpload(req) },
        sharedFiles = {
            if (settings[SettingsRegistry.shareWebEnabled]) UiState.selection.toList().map {
                io.localsync.media.MediaServer.SharedFile(it.name, it)
            } else emptyList()
        },
        onSharedDownloaded = { sf ->
            if (uiVisible) UiState.successDialog.value = UiState.SuccessInfo(
                S.plural(R.plurals.notif_received_files, 1, S(R.string.sender_web), 1), listOf(sf.file))
            Notifier.received(ctx, S(R.string.sender_web), 1, sf.file.length())
        }
    )

    private fun selfAppInfo(): io.localsync.media.MediaServer.SelfApp? = runCatching {
        val ai = ctx.applicationInfo
        val apk = java.io.File(ai.sourceDir)
        if (!apk.isFile || !apk.canRead()) return@runCatching null
        val verName = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val verCode = runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
        }.getOrDefault(0)
        val label = runCatching {
            ctx.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("LocalSync")
        io.localsync.media.MediaServer.SelfApp(
            apk = apk,
            appName = label,
            version = if (verName.isEmpty()) "$verCode" else "$verName ($verCode)",
            deviceName = node.name,
            downloadName = "LocalSync-$verName.apk"
        )
    }.getOrNull()

    private fun mediaRoots(): List<io.localsync.media.MediaServer.Root> {
        val multi = settings[SettingsRegistry.mediaDirs]
            .split('\n', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (multi.isNotEmpty()) {
            val out = ArrayList<io.localsync.media.MediaServer.Root>()
            val seen = HashSet<String>()
            multi.forEachIndexed { i, p ->
                val f = File(p)
                if (!f.isDirectory || !f.canRead()) return@forEachIndexed
                val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                if (seen.any { canon.startsWith(it + File.separator) || canon == it }) return@forEachIndexed
                seen += canon
                out += io.localsync.media.MediaServer.Root("m${i + 1}", f)
            }
            if (out.isNotEmpty()) return out
        }
        val dir = mediaLibDir()
        return if (dir.isDirectory) listOf(io.localsync.media.MediaServer.Root("media", dir)) else emptyList()
    }

    fun mediaDirList(): List<String> = settings[SettingsRegistry.mediaDirs]
        .split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun addMediaDir(path: String): Boolean {
        val f = File(path)
        if (!f.isDirectory || !f.canRead()) return false
        val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        val cur = mediaDirList()
        if (cur.any { runCatching { File(it).canonicalPath }.getOrDefault(it) == canon }) return false
        settings.set(SettingsRegistry.mediaDirs, (cur + canon).joinToString("\n"))
        media.invalidateCache(); refreshMediaState()
        return true
    }

    fun removeMediaDir(path: String) {
        val canon = runCatching { File(path).canonicalPath }.getOrDefault(path)
        val rest = mediaDirList().filter {
            runCatching { File(it).canonicalPath }.getOrDefault(it) != canon
        }
        settings.set(SettingsRegistry.mediaDirs, rest.joinToString("\n"))
        media.invalidateCache(); refreshMediaState()
    }

    fun clearMediaDirs() {
        settings.set(SettingsRegistry.mediaDirs, "")
        media.invalidateCache(); refreshMediaState()
    }

    fun mediaLibDir(): File {
        val custom = settings[SettingsRegistry.mediaDir].trim()
        if (custom.isNotEmpty()) {
            val f = File(custom)
            if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f
        }
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "localsync/Media")
        if ((pub.isDirectory || pub.mkdirs()) && pub.canWrite()) return pub
        return File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Media").apply { mkdirs() }
    }

    fun setMediaLibDir(path: String?): Boolean {
        if (path != null && !Saf.writable(path)) return false
        if (path == null) settings.reset(SettingsRegistry.mediaDir) else settings.set(SettingsRegistry.mediaDir, path)
        media.invalidateCache()
        refreshMediaState()
        return true
    }

    fun customMediaLibDir(): String? = settings[SettingsRegistry.mediaDir].ifEmpty { null }

    fun rescanMedia() {
        sched.execute {
            val n = runCatching { media.scan(force = true).size }.getOrDefault(0)
            _mediaState.update { it.copy(files = n) }
            changed()
        }
    }

    fun mediaFileCount(): Int = media.cachedCount()

    private val _mediaState = MutableStateFlow(MediaState())
    val mediaState: StateFlow<MediaState> = _mediaState

    data class MediaState(
        val running: Boolean = false,
        val port: Int = -1,
        val files: Int = 0,
        val url: String = "",
        val playlistUrl: String = "",
        val shareUrl: String = ""
    )

    fun isMediaRunning(): Boolean = media.isRunning

    private fun localIp(): String = localAddress().substringBeforeLast(':')

    fun startMedia(): Boolean {
        if (media.isRunning) { refreshMediaState(); return true }
        val base = settings[SettingsRegistry.mediaPort]
        val candidates = LinkedHashSet<Int>()
        candidates += base
        profile.mediaPorts.forEach { p -> if (p != base) candidates += p }
        val rnd = java.util.Random()
        var tries = 0
        while (candidates.size < 8 + profile.mediaPorts.size && tries++ < 200) {
            candidates += 40000 + rnd.nextInt(25000)
        }
        var ok = false
        var lastErr: Exception? = null
        var used: Int? = null
        for (p in candidates) {
            try {
                media.start(p)
                ok = true; used = p
                break
            } catch (e: Exception) {
                lastErr = e
                val bindFail = e is java.net.BindException || e.cause is java.net.BindException
                if (!bindFail) break
            }
        }
        if (!ok) {
            addLog(S(R.string.log_media_start_failed, lastErr?.message.orEmpty()))
            refreshMediaState()
            return false
        }
        mediaFellBackTo = used?.takeIf { it != base }
        if (mediaFellBackTo != null) addLog(S(R.string.log_media_port_fallback, base, mediaFellBackTo!!))
        addLog(S(R.string.log_media_started, media.port))
        refreshMediaState()
        runCatching { node.refreshAnnouncement() }
        return true
    }
    @Volatile
    private var mediaFellBackTo: Int? = null

    fun stopMedia(silent: Boolean = false) {
        if (!media.isRunning) { refreshMediaState(); return }
        media.stop()
        if (!silent) addLog(S(R.string.log_media_stopped))
        refreshMediaState()
        runCatching { node.refreshAnnouncement() }
    }

    private fun refreshMediaState() {
        val running = media.isRunning
        val port = media.port
        if (!running) {
            _mediaState.value = MediaState(running = false, port = -1)
            return
        }
        val t = settings[SettingsRegistry.mediaToken].trim()
        val suffix = if (t.isEmpty()) "" else "?t=" + io.localsync.media.MediaServer.urlEncode(t)
        val base = "http://${localIp()}:$port"
        _mediaState.value = MediaState(
            running = true, port = port, files = _mediaState.value.files,
            url = base + "/" + suffix,
            playlistUrl = base + io.localsync.media.MediaServer.PLAYLIST_PATH + suffix,
            shareUrl = base + io.localsync.media.MediaServer.SHARE_PATH + suffix
        )
        sched.execute {
            val n = runCatching { media.scan(force = true).size }.getOrDefault(0)
            _mediaState.update { it.copy(files = n) }
            changed()
        }
    }

    private fun applyMediaSettings() {
        val want = settings[SettingsRegistry.mediaEnabled]
        if (want && !media.isRunning) startMedia()
        else if (!want && media.isRunning) stopMedia(silent = true)
        else if (media.isRunning) {
            val wanted = settings[SettingsRegistry.mediaPort]
            val fellBack = mediaFellBackTo
            val stale = if (fellBack != null) wanted != fellBack && media.port != wanted else media.port != wanted
            if (stale) { stopMedia(silent = true); startMedia() }
            else refreshMediaState()
        }
    }

    val log = ArrayList<String>()

    data class SendingNow(
        val peer: String, val files: Int, val done: Int,
        val bytes: Long, val totalBytes: Long, val at: Long,
        val speedBps: Double = 0.0
    )

    private val _sendingLive = MutableStateFlow<Map<String, SendingNow>>(emptyMap())
    val sendingLive: StateFlow<Map<String, SendingNow>> = _sendingLive

    private val sendMeters = java.util.concurrent.ConcurrentHashMap<String, RateMeter>()

    private val endedSends = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private var lastSendUi = 0L
    private fun onSendProgress(id: String, peer: String, files: Int, done: Int, bytes: Long, totalBytes: Long) {
        if (id in endedSends) return
        val now = System.currentTimeMillis()
        val meter = sendMeters.getOrPut(id) { RateMeter() }
        meter.sample(now, bytes)
        if (now - lastSendUi < 120) return
        lastSendUi = now
        val sp = meter.rateBps()
        _sendingLive.update { m ->
            (m.filterValues { now - it.at < 3000 }) +
                (id to SendingNow(peer, files, done, bytes, totalBytes, now, sp))
        }
    }

    private fun onSendEnd(id: String) {
        endedSends += id
        sendMeters.remove(id)
        _sendingLive.update { m -> m - id }
        sched.schedule({ endedSends.remove(id) }, 60, TimeUnit.SECONDS)
    }

    data class ReceivingNow(
        val sender: String, val files: Int, val done: Int,
        val bytes: Long, val totalBytes: Long, val at: Long,
        val speedBps: Double = 0.0
    )

    private val _receiving = MutableStateFlow<Map<String, ReceivingNow>>(emptyMap())
    val receiving: StateFlow<Map<String, ReceivingNow>> = _receiving

    private val recvMeters = java.util.concurrent.ConcurrentHashMap<String, RateMeter>()

    private val endedRecv = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val recvKeyOwner = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun clearProgressNotifsOf(senderId: String) {
        val names = java.util.HashSet<String>().apply {
            add(senderId)
            runCatching { node.trustedPeers().firstOrNull { it.deviceId == senderId }?.name }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        recvKeyOwner.entries.filter { it.value in names }.map { it.key }.forEach { k ->
            recvKeyOwner.remove(k)
            recvMeters.remove(k)
            endedRecv += k
            runCatching { Notifier.cancelProgress(ctx, k) }
            _receiving.update { m -> m - k }
            sched.schedule({ endedRecv.remove(k) }, 60, TimeUnit.SECONDS)
        }
    }

    private var lastRecvUi = 0L
    private var lastRecvNotif = 0L
    private fun onReceiveProgress(sKey: String, sender: String, files: Int, done: Int, bytes: Long, totalBytes: Long) {
        if (sKey in endedRecv) return
        val now = System.currentTimeMillis()
        val meter = recvMeters.getOrPut(sKey) { RateMeter() }
        meter.sample(now, bytes)
        recvKeyOwner[sKey] = sender
        val complete = files > 0 && done >= files
        if (complete) {
            endedRecv += sKey
            recvMeters.remove(sKey)
            Notifier.cancelProgress(ctx, sKey)
            _receiving.update { m -> m - sKey }
            sched.schedule({ endedRecv.remove(sKey) }, 60, TimeUnit.SECONDS)
            return
        }
        if (now - lastRecvUi < 120) return
        lastRecvUi = now
        val sp = meter.rateBps()
        _receiving.update { m ->
            (m.filterValues { now - it.at < 3000 }) +
                (sKey to ReceivingNow(sender, files, done, bytes, totalBytes, now, sp))
        }
        if (now - lastRecvNotif >= 500) {
            lastRecvNotif = now
            val detail = S(R.string.page_of, done, files)
            Notifier.progressReceive(ctx, sKey, sender, bytes, totalBytes, detail)
        }
    }

    private val sweepLive = Executors.newSingleThreadScheduledExecutor { Thread(it, "localsync-live-sweep").apply { isDaemon = true } }
    private fun startLiveSweep() {
        sweepLive.scheduleWithFixedDelay({
            runCatching {
                val now = System.currentTimeMillis()
                _sendingLive.update { m -> m.filterValues { now - it.at < 3000 } }
                _receiving.update { m -> m.filterValues { now - it.at < 3000 } }
                if (sendMeters.size > 32) sendMeters.keys.retainAll(_sendingLive.value.keys)
                if (recvMeters.size > 32) recvMeters.keys.retainAll(_receiving.value.keys)
            }
        }, 1, 1, TimeUnit.SECONDS)
    }
    private val conflicts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val conflictCount: Int get() = conflicts.size
    private fun noteConflict(folder: String, path: String, name: String) { conflicts += "folder:$folder/$path" }
    fun conflictSummary(): Map<String, List<String>> =
        conflicts.sorted().groupBy { it.substringBeforeLast('/').removePrefix("folder:") }
            .mapValues { e -> e.value.map { it.substringAfterLast('/') } }
    fun dismissConflicts() { if (conflicts.isNotEmpty()) { conflicts.clear(); changed() } }
    private fun wireFolder(f: FolderCollection) { f.onConflict = { folder, path, name -> noteConflict(folder, path, name); changed() } }
    fun pendingDownloads(): Int = node.folders().values.sumOf { it.needs().size }

    private val _missingFolders = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val missingFolders: StateFlow<Map<String, Set<String>>> = _missingFolders

    fun noteMissingFolders(peerId: String, ids: Collection<String>) {
        val s = ids.toSet()
        val cur = _missingFolders.value
        if (s.isEmpty()) {
            if (cur.containsKey(peerId)) { _missingFolders.value = cur - peerId; changed() }
            return
        }
        if (cur[peerId] == s) return
        _missingFolders.value = cur + (peerId to s)
        changed()
    }

    fun missingFolderIds(): Set<String> {
        val known = folderConfigs().keys
        return _missingFolders.value.values.flatten().filter { it !in known }.toSet()
    }

    fun syncBudgetMs(): Long = node.syncBudgetMs


    data class FolderSyncStat(
        val id: String,
        val scanned: Int = 0,
        val scannedBytes: Long = 0,
        val synced: Int = 0,
        val syncedBytes: Long = 0
    ) {
        val pending: Int get() = (scanned - synced).coerceAtLeast(0)
        val pendingBytes: Long get() = (scannedBytes - syncedBytes).coerceAtLeast(0)
    }

    data class SyncPanelStats(
        val folders: List<FolderSyncStat>,
        val lastSyncAt: Long
    ) {
        val totalScanned: Int get() = folders.sumOf { it.scanned }
        val totalSynced: Int get() = folders.sumOf { it.synced }
        val totalBytes: Long get() = folders.sumOf { it.scannedBytes }
        val totalSyncedBytes: Long get() = folders.sumOf { it.syncedBytes }
    }

    fun syncPanel(): SyncPanelStats {
        val fs = node.folders()
        val list = folderConfigs().mapNotNull { (id, path) ->
            val f = fs[id] ?: return@mapNotNull null
            val root = f.spec.root
            var scanned = 0; var scannedBytes = 0L
            runCatching { f.tokens() }.getOrNull()?.forEach { (_, tok) ->
                scanned++
                tok.substringBefore(':').toLongOrNull()?.let { scannedBytes += it }
            }
            var synced = 0; var syncedBytes = 0L
            runCatching {
                node.store.stateDigests("folder:$id").forEach { (key, d) ->
                    if (d.alive && !d.shadow) {
                        val file = File(root, key)
                        if (file.isFile) { synced++; syncedBytes += file.length() }
                    }
                }
            }
            FolderSyncStat(id, scanned, scannedBytes, synced, syncedBytes)
        }
        return SyncPanelStats(list, lastSyncAt)
    }

    @Volatile
    var lastSyncAt: Long = 0
        private set

    @Volatile
    var startedAt: Long = 0
        private set

    private val _receivedLoaded = MutableStateFlow(false)
    val receivedLoaded: StateFlow<Boolean> = _receivedLoaded


    private val settingsScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    private fun applySettings() {
        val r = SettingsRegistry
        val w = settings[r.window]
        node.reconfigure(io.localsync.NodeConfig(
            windowAdaptive = w == "auto",
            window = w.toIntOrNull() ?: 4,
            compression = settings[r.compression],
            quota = io.localsync.send.QuickSendQuota(
                maxFileUnpaired = settings[r.quotaFileMb].toLong() shl 20,
                maxSessionUnpaired = settings[r.quotaSessionMb].toLong() shl 20,
                sessionsPerSender = settings[r.sessionsPerSender],
                maxSessions = settings[r.maxSessions]),
            maxConnections = settings[r.maxConns]))
        applyRate()
        val name = settings[r.deviceName].ifEmpty { Build.MODEL ?: "Android" }
        if (name != node.name) node.name = name
        node.inbox = inboxDir()
        node.localSendCompat = settings[r.localSendCompat]
        node.localSendAutoAccept = settings[r.autoAcceptLocalSend] && settings[r.transferEnabled]
        node.localSendDeviceType = settings[r.deviceType]
        peerSched.values.forEach { it.intervalMs = it.intervalMs.coerceIn(baseSyncMs(), maxSyncMs()) }
        if (asleep && settings[r.idleTimeoutMin] <= 0) {
            sched.execute { wake() }
        } else {
            idleSchedule()
        }
        runCatching { applyMediaSettings() }
        debug("settings applied: window=$w compression=${settings[r.compression]} rate=${rateLimitMB()}MB/s")
        changed()
    }

    fun baseSyncMs(): Long = settings[SettingsRegistry.syncMinS] * 1000L
    fun maxSyncMs(): Long = maxOf(baseSyncMs(), settings[SettingsRegistry.syncMaxMin] * 60_000L)


    var devUnlocked: Boolean
        get() = prefs.getBoolean("devUnlocked", false)
        set(v) { prefs.edit().putBoolean("devUnlocked", v).apply() }

    fun needsOnboarding(): Boolean = !prefs.getBoolean("onboarded", false)

    fun finishOnboarding(name: String?) {
        name?.trim()?.takeIf { it.isNotEmpty() && it != node.name }?.let { rename(it) }
        prefs.edit().putBoolean("onboarded", true).apply()
        changed()
    }

    init {
        if (legacyInstall) prefs.edit().putBoolean("onboarded", true).apply()
        node.inbox = inboxDir()
        node.onFileReceivedFrom = { rf -> onReceived(rf) }
        node.onPairingRequest = { p ->
            addLog(S(R.string.log_pair_request, peerLabel(p.peerName)))
            showPairing(p)
            Notifier.pairing(ctx, peerLabel(p.peerName), p.code)
        }
        node.onIncomingOfferAsync = { offer, answer -> askUser(offer, answer) }
        node.onMessage = { m -> onMessage(m) }
        node.onIncomingTraffic = { onIncomingTraffic() }
        node.onReceiveProgress = { sKey, sName, total, done, bytes, tot -> onReceiveProgress(sKey, sName, total, done, bytes, tot) }
        node.tempDir = File(ctx.cacheDir, "text").apply { mkdirs() }
        node.messageSeen = { peer, id -> runCatching { messages.hasIncoming(peer, id) }.getOrDefault(false) }
        sched.execute { runCatching { messages.prune(); reloadChat(); reloadReceived(); _receivedLoaded.value = true; queue.recover() } }
        if (folderConfigs().isEmpty()) {
            val def = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "localsync/sync"
            )
            if ((def.isDirectory || def.mkdirs()) && def.canWrite() && def.isDirectory) {
                runCatching {
                    val ok = prefs.edit().putString("folders", JSONObject().put("sync", def.absolutePath).toString()).commit()
                    if (!ok) addLog(S(R.string.log_default_folder_fail))
                }.onFailure { addLog(S(R.string.log_default_folder_fail)) }
            } else {
                addLog(S(R.string.log_default_folder_fail))
            }
        }
        val acl = folderAcl()
        val flt = folderFilters()
        folderConfigs().forEach { (id, path) ->
            runCatching {
                val f = node.registerFolder(FolderSpec(id, File(path), allowedPeers = acl[id],
                    filters = flt[id]?.first.orEmpty(), maxFileSize = flt[id]?.second))
                wireFolder(f)
            }
        }
        node.avatar = avatarToken()
        node.mediaPortProvider = { if (media.isRunning) media.port else 0 }
        node.mediaTokenProvider = { settings[SettingsRegistry.mediaToken].trim() }
        startLiveSweep()
    }

    private var wifiLock: android.net.wifi.WifiManager.MulticastLock? = null

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = ctx.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            wifiLock = wifi.createMulticastLock("localsync-mcast").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wifiLock = null
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        acquireMulticastLock()
        UiState.startingService.value = true
        try {
            val basePort = settings[SettingsRegistry.port]
            var bound = false
            var lastException: Exception? = null
            for (i in 0 until PORT_RETRIES) {
                try {
                    node.start(basePort + i, listOf(
                        NsdDiscovery(ctx, appLabel = profile.serviceLabel),
                        MulticastDiscovery(port = profile.multicastPort),
                        *(if (profile.localSendCompat)
                            arrayOf(SubnetScanner(httpsProbe = { base -> node.localSendSender?.fetchInfo(base) }))
                        else emptyArray())))
                    bound = true
                    break
                } catch (e: Exception) {
                    lastException = e
                    var cause: Throwable? = e
                    while (cause?.cause != null && cause !is java.net.BindException) cause = cause.cause
                    if (cause !is java.net.BindException) throw e
                }
            }
            if (!bound) throw lastException ?: RuntimeException("bind failed")
            node.rpcServer.plainRoute(node.paths.avatar) { body ->
                val token = String(body, Charsets.UTF_8).trim()
                AvatarStore.serveBytes(ctx, token) ?: ByteArray(0)
            }
            node.onPeerAvatar = { peerId, av ->
                runCatching { peerAvatar(peerId, av) }
            }
            node.onPeerMissingFolders = { peerId, missing ->
                runCatching {
                    noteMissingFolders(peerId, missing)
                    if (missing.isNotEmpty()) {
                        val alias = discovered().firstOrNull { it.deviceId == peerId }?.alias ?: peerId.take(8)
                        addLog(S(R.string.log_missing_folders, alias, missing.joinToString(", ")))
                    }
                }
            }
            node.discovery?.addListener { onDiscoveryEvent() }
            startedAt = System.currentTimeMillis()
            prefs.edit().putBoolean("serviceWasUp", true).apply()
            addLog(S(R.string.log_started, node.port))
        } catch (e: Exception) {
            addLog(S(R.string.log_start_failed, e.message.orEmpty()))
            started.set(false)
        } finally {
            UiState.startingService.value = false
        }
        sched.scheduleWithFixedDelay({ runCatching { if (!asleep) syncDue() } }, 20, 15, TimeUnit.SECONDS)
        sched.execute { watchFolders() }
        sched.scheduleWithFixedDelay({ runCatching { if (!asleep) reprobeKnown() } }, 3, 120, TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ runCatching { node.collectGarbage() } }, 1, 24, TimeUnit.HOURS)
        sched.scheduleWithFixedDelay({ runCatching { mediaWatchdog() } }, 20, 30, TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ runCatching { sweepFolderTemps() } }, 1, 10, TimeUnit.MINUTES)
        idleSchedule()
        sched.execute { watchNetwork() }
        refreshDiscovery()
        if (settings[SettingsRegistry.mediaEnabled]) sched.execute { runCatching { startMedia() } }
    }


    /**
     * Restarts the media server if it claims to be running but does not answer on loopback.
     * Covers the "running but frozen" state users reported.
     */
    private fun mediaWatchdog() {
        if (!media.isRunning) return
        if (media.selfCheck()) return
        Log.w(TAG, "media server frozen (no loopback answer), restarting")
        runCatching { stopMedia(silent = true) }
        runCatching { startMedia() }
        addLog(S(R.string.log_media_started, media.port))
        refreshMediaState()
    }

    /** Cleans orphaned .lstmp-* temp files left behind by interrupted transfers. */
    private fun sweepFolderTemps() {
        var n = 0
        runCatching { node.folders().values.forEach { n += it.sweepTemps() } }
        if (n > 0) Log.i(TAG, "swept $n orphan temp files")
    }

    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var netDebounce: java.util.concurrent.ScheduledFuture<*>? = null

    private fun watchNetwork() {
        if (netCallback != null) return
        _network.value = describeNetwork()
        runCatching {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val req = android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
                .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = onNetworkChanged(true)
                override fun onLost(network: android.net.Network) = onNetworkChanged(false)
                override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) = onNetworkChanged(true)
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        }.onFailure { Log.w(TAG, "network callback failed", it) }
    }

    private fun onNetworkChanged(up: Boolean) {
        synchronized(this) {
            netDebounce?.cancel(false)
            netDebounce = sched.schedule({
                val before = _network.value
                _network.value = describeNetwork()
                if (before == _network.value && up) return@schedule
                node.discovery?.clear()
                if (up) {
                    addLog(S(R.string.log_network_changed, _network.value?.describe().orEmpty()))
                    scanIo.execute { runCatching { node.discovery?.refresh() } }
                    peerSched.clear()
                    sched.schedule({ syncAllNow(auto = true) }, 2, TimeUnit.SECONDS)
                } else addLog(S(R.string.log_network_lost))
                changed()
            }, 1500, TimeUnit.MILLISECONDS)
        }
    }

    fun describeNetwork(): NetInfo? = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
        val wifi = caps.any { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) }
        val eth = caps.any { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) }
        val ip = localAddress().substringBefore(':').takeIf { it != "?" }
        when {
            wifi -> {
                @Suppress("DEPRECATION")
                val ssid = runCatching {
                    (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo?.ssid
                }.getOrNull()?.trim('"')?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
                NetInfo("wifi", ssid, ip)
            }
            eth -> NetInfo("eth", null, ip)
            ip != null -> NetInfo("other", null, ip)
            else -> NetInfo("none", null, null)
        }
    }.getOrNull()


    fun rateLimitMB(): Int = settings[SettingsRegistry.rateMb]
    fun bgSlow(): Boolean = settings[SettingsRegistry.bgSlow]

    private fun applyRate() {
        val user = rateLimitMB().toLong() * 1024 * 1024
        val bg = BG_RATE_MB.toLong() * 1024 * 1024
        node.rateBps = if (!uiVisible && bgSlow()) (if (user <= 0) bg else minOf(user, bg)) else user
    }

    fun stop() {
        watcher.stop()
        runCatching { stopMedia(silent = true) }
        node.stop(); started.set(false)
        releaseMulticastLock()
        prefs.edit().putBoolean("serviceWasUp", false).apply()
        idleCancel()
        asleep = false
        changed()
    }


    @Volatile
    private var asleep = false
    private var idleFuture: java.util.concurrent.ScheduledFuture<*>? = null

    @Volatile
    private var lastActivityAt = System.currentTimeMillis()

    fun idleMsLeft(): Long {
        if (asleep) return 0
        val min = settings[SettingsRegistry.idleTimeoutMin]
        if (min <= 0 || !started.get()) return -1
        val elapsed = System.currentTimeMillis() - lastActivityAt
        return (min * 60_000L - elapsed).coerceAtLeast(0)
    }

    fun isAsleep(): Boolean = asleep

    private fun touch() {
        lastActivityAt = System.currentTimeMillis()
    }

    private fun idleSchedule() {
        idleCancel()
        val min = settings[SettingsRegistry.idleTimeoutMin]
        if (min <= 0 || !started.get()) return
        idleFuture = sched.schedule({ runCatching { maybeSleep() } }, min * 60_000L, TimeUnit.MILLISECONDS)
    }

    private fun idleCancel() {
        idleFuture?.cancel(false); idleFuture = null
    }

    private fun maybeSleep() {
        if (asleep || !started.get()) return
        val min = settings[SettingsRegistry.idleTimeoutMin]
        if (min <= 0) return
        if (System.currentTimeMillis() - lastActivityAt < min * 60_000L) { idleSchedule(); return }
        asleep = true
        runCatching { node.stopDiscovery() }
        watcher.stop()
        runCatching {
            val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            netCallback?.let { cm?.unregisterNetworkCallback(it) }
            netCallback = null
        }
        peerSched.clear()
        addLog(S(R.string.log_idle_sleep))
        changed()
    }

    fun wake() {
        if (!started.get()) return
        if (!asleep) { touch(); return }
        asleep = false
        runCatching { node.startDiscovery() }
        watchFolders()
        watchNetwork()
        syncAllNow(auto = true)
        addLog(S(R.string.log_idle_wake))
        changed()
        idleSchedule()
    }

    @Volatile
    private var lastWakeAt = 0L
    private fun onIncomingTraffic() {
        touch()
        if (!asleep) return
        val now = System.currentTimeMillis()
        if (now - lastWakeAt < 5_000) return
        lastWakeAt = now
        sched.execute { wake() }
    }

    fun autostartEnabled(): Boolean = settings[SettingsRegistry.autoStart]

    fun isServiceUp(): Boolean = node.port > 0

    fun ensureServiceUp() {
        if (isServiceUp()) return
        runCatching { SyncService.start(ctx) }
            .onFailure { Log.w(TAG, "ensure service up failed", it) }
    }

    fun ensureShareReady() {
        ensureServiceUp()
        if (!settings[SettingsRegistry.shareWebEnabled]) return
        if (!media.isRunning) sched.execute { runCatching { startMedia() } }
    }

    fun shareWebEnabled(): Boolean = settings[SettingsRegistry.shareWebEnabled]

    fun setShareWebEnabled(on: Boolean) {
        settings.set(SettingsRegistry.shareWebEnabled, on)
        if (on) {
            ensureServiceUp()
            if (!media.isRunning) sched.execute { runCatching { startMedia() } }
        }
        changed()
    }


    private inner class PeerSched(@Volatile var intervalMs: Long = baseSyncMs(), @Volatile var nextAt: Long = 0)
    private val peerSched = java.util.concurrent.ConcurrentHashMap<String, PeerSched>()

    private fun recordSync(id: String, changedSomething: Boolean) {
        val s = peerSched.getOrPut(id) { PeerSched() }
        s.intervalMs = if (changedSomething) baseSyncMs() else minOf(s.intervalMs * 2, maxSyncMs())
        s.nextAt = System.currentTimeMillis() + effectiveInterval(s.intervalMs)
    }

    private fun effectiveInterval(ms: Long) = if (uiVisible) ms else minOf(ms * 2, maxSyncMs())

    fun syncCadence(): String {
        if (!syncEnabled()) return S(R.string.cadence_sync_off)
        val online = node.trustedPeers().map { it.deviceId }.toSet().intersect(discovered().map { it.deviceId }.toSet())
        if (online.isEmpty()) return S(R.string.cadence_no_peers)
        val ms = online.minOf { effectiveInterval(peerSched[it]?.intervalMs ?: baseSyncMs()) }
        return S(R.string.cadence_every, Fmt.interval(ms))
    }

    private fun syncDue() {
        if (!syncEnabled()) return
        val now = System.currentTimeMillis()
        val trusted = node.trustedPeers().map { it.deviceId }.toSet()
        val due = discovered().filter { it.deviceId in trusted && now >= (peerSched[it.deviceId]?.nextAt ?: 0L) }
        if (due.isNotEmpty()) runSync(due, auto = true)
    }

    private val watcher = FolderWatch { kick() }
    private var kickFuture: java.util.concurrent.ScheduledFuture<*>? = null

    private fun watchFolders() = runCatching {
        watcher.watch(node.folders().mapValues { it.value.spec.root })
    }.onFailure { Log.w(TAG, "folder watch failed", it) }

    fun kick() {
        synchronized(this) {
            kickFuture?.cancel(false)
            kickFuture = sched.schedule({ onKick() }, 1500, TimeUnit.MILLISECONDS)
        }
    }

    private fun onKick() {
        if (!started.get()) return
        if (asleep) return
        if (!syncEnabled()) return
        if (syncing.get()) { synchronized(this) { kickFuture = sched.schedule({ onKick() }, 3, TimeUnit.SECONDS) }; return }
        val r = runCatching { node.engine.scan() }.getOrNull() ?: return
        if (r.opCount == 0) return
        val trusted = node.trustedPeers().map { it.deviceId }.toSet()
        val online = discovered().filter { it.deviceId in trusted }
        online.forEach { peerSched.remove(it.deviceId) }
        if (online.isNotEmpty()) runSync(online, auto = true, scanFirst = false)
    }

    private val onlineTrusted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val discoveryDebounce = java.util.concurrent.atomic.AtomicBoolean(false)
    private fun onDiscoveryEvent() {
        val trusted = node.trustedPeers().map { it.deviceId }.toSet()
        val now = discovered().filter { it.deviceId in trusted }
        val fresh = now.filter { onlineTrusted.add(it.deviceId) }
        onlineTrusted.retainAll(now.map { it.deviceId }.toSet())
        if (fresh.isNotEmpty() && started.get()) sched.execute {
            if (syncEnabled()) {
                fresh.forEach { peerSched.remove(it.deviceId) }
                runSync(fresh, auto = true)
            }
        }
        if (discoveryDebounce.compareAndSet(false, true)) {
            sched.schedule({
                discoveryDebounce.set(false)
                changed()
                _scanning.value = if (discovered().isNotEmpty()) false else _scanning.value
                discovered().forEach { d -> if (d.avatar.startsWith(AvatarStore.PREFIX_IMG)) notePeerAvatar(d.deviceId, d.avatar) }
            }, 250, TimeUnit.MILLISECONDS)
        }
    }
    fun discovered(): List<DiscoveredDevice> = node.discovery?.devices().orEmpty()

    fun device(id: String): DiscoveredDevice? = discovered().firstOrNull { it.deviceId == id }


    data class Known(val id: String, val alias: String, val fp: String, val pub: String, val addr: String, val app: String = "localsync")

    fun knownDevices(): List<Known> {
        val o = JSONObject(prefs.getString("known", "{}")!!)
        return o.keys().asSequence().mapNotNull { k ->
            runCatching {
                val j = o.getJSONObject(k)
                val addr = j.getString("addr")
                val pub = j.optString("pub")
                val app = j.optString("app", if (addr.contains(":53317") || addr.startsWith("https", true)) "localsend" else "localsync")
                Known(k, j.getString("alias"), j.optString("fp"), pub, addr, app)
            }.getOrNull()
        }.toList()
    }

    private fun saveKnown(d: DiscoveredDevice) = synchronized(prefs) {
        val o = JSONObject(prefs.getString("known", "{}")!!)
        o.put(d.deviceId, JSONObject().put("alias", d.alias).put("fp", d.fingerprint).put("pub", d.pub).put("addr", d.baseUrl)
            .put("app", d.app)
            .put("at", System.currentTimeMillis()))
        prefs.edit().putString("known", o.toString()).apply()
    }

    fun forgetKnown(id: String) = synchronized(prefs) {
        val o = JSONObject(prefs.getString("known", "{}")!!)
        o.remove(id)
        prefs.edit().putString("known", o.toString()).apply()
        changed()
    }

    fun isKnown(id: String) = knownDevices().any { it.id == id }

    private fun reprobeKnown() {
        if (asleep) return
        val online = discovered().map { it.deviceId }.toSet()
        for (k in knownDevices()) {
            if (k.id in online) continue
            lane(k.id).execute { probeNow(k.addr, expectId = k.id, quiet = true) }
        }
    }

    fun isPaired(id: String) = node.trustedPeers().any { it.deviceId == id }

    fun pair(baseUrl: String) = lane(baseUrl).execute {
        try {
            showPairing(node.startPairing(baseUrl))
        } catch (e: Exception) {
            addLog(S(R.string.log_pair_failed, e.message.orEmpty()))
        }
    }

    private fun showPairing(p: PendingPairing) {
        _pairings.update { list -> list.filterNot { it.peerId == p.peerId } + p }
        changed()
    }

    private fun dismissPairing(p: PendingPairing) = _pairings.update { list -> list.filterNot { it.peerId == p.peerId } }

    fun confirmPairing(p: PendingPairing, acceptKeyChange: Boolean = false) = lane(p.peerId).execute {
        dismissPairing(p)
        runCatching { node.confirmPairing(p.peerId, acceptKeyChange) }
            .onSuccess {
                if (p.keyChanged) addLog(S(R.string.log_key_updated, peerLabel(p.peerName), p.previousFingerprint?.take(8).orEmpty(), p.fingerprint.take(8)))
                addLog(S(R.string.log_paired, peerLabel(p.peerName)))
                if (_untrusted.value?.deviceId == p.peerId) _untrusted.value = null
                peerSched.remove(p.peerId)
                sched.execute { device(p.peerId)?.let { runSync(listOf(it), auto = true) } }
            }
            .onFailure {
                if (it is io.localsync.crypto.KeyChangedException) {
                    addLog(S(R.string.log_key_change_kept, peerLabel(p.peerName)))
                    node.rejectPairing(p.peerId)
                } else addLog(S(R.string.log_pair_failed, it.message.orEmpty()))
            }
        changed()
    }

    fun rejectPairing(p: PendingPairing) {
        dismissPairing(p)
        node.rejectPairing(p.peerId)
    }

    fun unpair(id: String) = lane(id).execute { node.unpair(id); forgetKnown(id); changed() }


    fun setTrusted(id: String, trusted: Boolean) = lane(id).execute {
        node.setTrusted(id, trusted)
        addLog(if (trusted) S(R.string.log_trusted, peerLabel(id)) else S(R.string.log_untrusted, peerLabel(id)))
        changed()
    }

    fun isTrusted(id: String): Boolean = node.isTrusted(id)


    fun syncAllNow(auto: Boolean = false) {
        if (!syncEnabled()) { if (!auto) UiState.toast.value = S(R.string.cadence_sync_off); return }
        if (asleep) sched.execute { wake() } else touch()
        val trusted = node.trustedPeers().associateBy { it.deviceId }
        val online = discovered().filter { it.deviceId in trusted }
        if (online.isEmpty()) { if (!auto) addLog(S(R.string.log_no_paired_nearby)); return }
        runSync(online, auto)
    }

    private fun runSync(online: List<DiscoveredDevice>, auto: Boolean, scanFirst: Boolean = true) {
        if (!syncing.compareAndSet(false, true)) return
        try {
            if (scanFirst) node.engine.scan()
            for (d in online) {
                if (!busy.add(d.deviceId)) continue
                lane(d.deviceId).execute {
                    try {
                        val rep = node.syncWith(PeerAddr(d.baseUrl, d.deviceId), scan = false)
                        val hasMore = rep.budgetExceeded || rep.filesPending > 0
                        recordSync(d.deviceId, rep.pulled + rep.pushed + rep.blocksIn + rep.blocksOut > 0 || rep.filesPending > 0)
                        if (hasMore) {
                            peerSched[d.deviceId]?.nextAt = System.currentTimeMillis() + 3_000
                            sched.schedule({ runCatching { syncDue() } }, 3, TimeUnit.SECONDS)
                        }
                        for (ev in rep.fileEvents) {
                            addLog(eventLine(d.alias, ev))
                        }
                        if (rep.budgetExceeded && rep.pulled + rep.pushed + rep.blocksIn + rep.blocksOut == 0) {
                            addLog(S(R.string.log_sync_budget, d.alias, Fmt.interval(syncBudgetMs())))
                        } else if (!auto || rep.pulled + rep.pushed + rep.blocksIn + rep.blocksOut > 0) {
                            addLog(S(R.string.log_synced, d.alias, rep.pulled, rep.pushed, rep.blocksIn, rep.blocksOut) +
                                    if (rep.filesPending > 0) S.plural(R.plurals.log_files_pending, rep.filesPending, rep.filesPending) else "")
                        } else if (rep.budgetExceeded) {
                            addLog(S(R.string.log_synced, d.alias, rep.pulled, rep.pushed, rep.blocksIn, rep.blocksOut) +
                                    S(R.string.log_sync_budget_tail, Fmt.interval(syncBudgetMs())) +
                                    if (rep.filesPending > 0) S.plural(R.plurals.log_files_pending, rep.filesPending, rep.filesPending) else "")
                        }
                        lastSyncAt = System.currentTimeMillis()
                    } catch (e: Exception) {
                        val host = runCatching { java.net.URL(d.baseUrl).host }.getOrNull()
                            ?: d.baseUrl.substringAfter("://").substringBefore(':')
                        var retry: io.localsync.net.SyncSession.Report? = null
                        try {
                            node.discovery?.refresh()
                            Thread.sleep(1500)
                        } catch (ie: InterruptedException) { }
                        val cands = linkedSetOf<Int>()
                        node.discovery?.devices()?.firstOrNull { it.deviceId == d.deviceId }?.port?.let { cands += it }
                        knownDevices().firstOrNull { it.id == d.deviceId }?.addr?.let {
                            runCatching { java.net.URL(it).port }.getOrNull()?.let { p -> cands += p }
                        }
                        cands += d.port
                        cands += profile.basePort
                        for (i in 0..4) cands += profile.basePort + i
                        for (p in cands.filter { it > 0 }.distinct()) {
                            val url = "http://$host:$p"
                            val ok = runCatching {
                                val conn = java.net.URL("$url/localsync/info").openConnection() as java.net.HttpURLConnection
                                conn.connectTimeout = 800; conn.readTimeout = 1500; conn.requestMethod = "GET"
                                val code = conn.responseCode; conn.disconnect(); code == 200
                            }.getOrDefault(false)
                            if (!ok) continue
                            retry = runCatching { node.syncWith(PeerAddr(url, d.deviceId), scan = false) }.getOrNull()
                            if (retry != null) {
                                runCatching {
                                    saveKnown(DiscoveredDevice(d.deviceId, d.alias, d.fingerprint, d.pub,
                                        host, p, System.currentTimeMillis(), "saved", "", "localsync", "http"))
                                }
                                break
                            }
                        }
                        if (retry != null) {
                            recordSync(d.deviceId, retry!!.pulled + retry!!.pushed + retry!!.blocksIn + retry!!.blocksOut > 0 || retry!!.filesPending > 0)
                            addLog(S(R.string.log_synced, d.alias, retry!!.pulled, retry!!.pushed, retry!!.blocksIn, retry!!.blocksOut) +
                                    if (retry!!.filesPending > 0) S.plural(R.plurals.log_files_pending, retry!!.filesPending, retry!!.filesPending) else "")
                            lastSyncAt = System.currentTimeMillis()
                            UiState.toast.value = S(R.string.toast_sync_retry_ok, d.alias)
                        } else {
                            recordSync(d.deviceId, false)
                            addLog(S(R.string.log_sync_failed, d.alias, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")))
                        }
                    } finally {
                        busy.remove(d.deviceId); changed()
                    }
                }
            }
        } catch (e: Exception) {
            addLog(S(R.string.log_sync_error, e.message.orEmpty()))
        } finally {
            syncing.set(false)
            changed()
        }
    }

    fun syncNowAsync() = sched.execute { syncAllNow(auto = false) }

    fun probe(baseUrl: String, expectId: String? = null, expectFp: String? = null, done: (DiscoveredDevice?) -> Unit) = lane(baseUrl).execute {
        val d = probeNow(baseUrl, expectId, expectFp, quiet = false)
        done(d)
        changed()
    }

    private fun probeNow(baseUrl: String, expectId: String? = null, expectFp: String? = null, quiet: Boolean): DiscoveredDevice? {
        val mine = runCatching {
            val info = node.fetchInfo(baseUrl)
            val u = java.net.URL(baseUrl)
            DiscoveredDevice(info.deviceId, info.name, info.fingerprint, info.pub, u.host,
                if (u.port > 0) u.port else info.port, System.currentTimeMillis(), "manual")
        }.getOrNull()
        if (mine != null) {
            if (!expectId.isNullOrEmpty() && mine.deviceId != expectId) { if (!quiet) addLog(S(R.string.log_qr_id_mismatch)); return null }
            if (!expectFp.isNullOrEmpty() && !mine.fingerprint.startsWith(expectFp, ignoreCase = true)) { if (!quiet) addLog(S(R.string.log_qr_fp_mismatch)); return null }
            node.discovery?.found(mine)
            saveKnown(mine)
            if (!quiet) addLog(S(R.string.log_device_added, mine.alias))
            changed()
            return mine
        }
        val lsCandidates = buildList {
            add(baseUrl)
            if (baseUrl.startsWith("http://", true)) add("https://" + baseUrl.substring(7)) else add(baseUrl)
            runCatching { java.net.URL(baseUrl) }.getOrNull()?.let { u ->
                if (u.port <= 0 || u.port == profile.basePort) {
                    val hostPort = u.host + ":53317"
                    add("http://$hostPort")
                    add("https://$hostPort")
                }
            }
        }.distinct()
        val sender = node.localSendSender ?: return null
        var ls: io.localsync.net.LocalSendInfo? = null
        var successUrl: String? = null
        for (cand in lsCandidates) {
            sender.fetchInfo(cand)?.let { ls = it; successUrl = cand; return@let }
            if (ls != null) break
        }
        if (ls == null) return null
        val su = runCatching { java.net.URL(successUrl!!) }.getOrNull()
        val host = su?.host ?: baseUrl.substringAfter("://").substringBefore('/').substringBefore(':')
        val proto = if (successUrl!!.startsWith("https", true)) "https" else "http"
        val d = DiscoveredDevice(
            deviceId = ls.fingerprint.ifEmpty { "ls:$host" },
            alias = ls.alias.ifEmpty { host },
            fingerprint = ls.fingerprint,
            pub = "",
            host = host,
            port = su?.port?.takeIf { it > 0 } ?: 53317,
            lastSeen = System.currentTimeMillis(), via = "manual",
            app = "localsend", protocol = proto
        )
        if (!expectId.isNullOrEmpty() && d.deviceId != expectId) { if (!quiet) addLog(S(R.string.log_qr_id_mismatch)); return null }
        if (!expectFp.isNullOrEmpty() && !d.fingerprint.startsWith(expectFp, ignoreCase = true)) { if (!quiet) addLog(S(R.string.log_qr_fp_mismatch)); return null }
        node.discovery?.found(d)
        saveKnown(d)
        if (!quiet) addLog(S(R.string.log_device_added, d.alias))
        changed()
        return d
    }

    fun refreshDiscovery() {
        if (asleep) sched.execute { wake() } else touch()
        _scanning.value = true
        java.util.concurrent.CompletableFuture.runAsync({
            try {
                node.discovery?.refresh()
            } finally {
                changed()
            }
        }, scanIo)
        sched.schedule({ if (discovered().isEmpty()) { _scanning.value = false; changed() } }, scanWindowMs, TimeUnit.MILLISECONDS)
    }

    fun syncWith(d: DiscoveredDevice) = lane(d.deviceId).execute {
        if (!syncEnabled()) { UiState.toast.value = S(R.string.cadence_sync_off); return@execute }
        if (!busy.add(d.deviceId)) return@execute
        try {
            runCatching { node.syncWith(PeerAddr(d.baseUrl, d.deviceId)) }
                .onSuccess { rep ->
                    recordSync(d.deviceId, rep.pulled + rep.pushed + rep.blocksIn + rep.blocksOut > 0 || rep.filesPending > 0)
                    noteMissingFolders(d.deviceId, rep.missingFolders)
                    if (rep.missingFolders.isNotEmpty())
                        addLog(S(R.string.log_missing_folders, d.alias, rep.missingFolders.joinToString(", ")))
                    when {
                        rep.budgetExceeded && rep.pulled + rep.pushed + rep.blocksIn + rep.blocksOut == 0 ->
                            addLog(S(R.string.log_sync_budget, d.alias, Fmt.interval(syncBudgetMs())))
                        rep.budgetExceeded ->
                            addLog(S(R.string.log_synced, d.alias, rep.pulled, rep.pushed, rep.blocksIn, rep.blocksOut) +
                                    S(R.string.log_sync_budget_tail, Fmt.interval(syncBudgetMs())) +
                                    if (rep.filesPending > 0) S.plural(R.plurals.log_files_pending, rep.filesPending, rep.filesPending) else "")
                        else ->
                            addLog(S(R.string.log_synced, d.alias, rep.pulled, rep.pushed, rep.blocksIn, rep.blocksOut) +
                                    if (rep.filesPending > 0) S.plural(R.plurals.log_files_pending, rep.filesPending, rep.filesPending) else "")
                    }
                    lastSyncAt = System.currentTimeMillis()
                }
                .onFailure { e ->
                        recordSync(d.deviceId, false)
                        val msg = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
                        addLog(if (TransferQueue.isUntrusted(msg))
                            S(R.string.log_sync_untrusted, d.alias, node.deviceId, d.deviceId)
                        else S(R.string.log_sync_failed, d.alias, msg))
                        if (TransferQueue.isUntrusted(msg)) noteUntrusted(d.deviceId, d.baseUrl)
                    }
        } finally {
            busy.remove(d.deviceId); changed()
        }
    }


    fun folderConfigs(): Map<String, String> {
        val o = JSONObject(prefs.getString("folders", "{}")!!)
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    fun folderAcl(): Map<String, Set<String>?> {
        val o = JSONObject(prefs.getString("folderAcl", "{}")!!)
        return o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }
    }

    fun setFolderAccess(id: String, allowed: Set<String>?) {
        val o = JSONObject(prefs.getString("folderAcl", "{}")!!)
        if (allowed == null) o.remove(id) else o.put(id, org.json.JSONArray(allowed.toList()))
        prefs.edit().putString("folderAcl", o.toString()).apply()
        runCatching { node.setFolderAccess(id, allowed) }
        addLog(when {
            allowed == null -> S(R.string.log_acl_all, id)
            allowed.isEmpty() -> S(R.string.log_acl_none, id)
            else -> S.plural(R.plurals.log_acl_some, allowed.size, id, allowed.size)
        })
        changed()
    }

    fun folderUri(id: String): String? = JSONObject(prefs.getString("folderUris", "{}")!!).optString(id).ifEmpty { null }

    fun addFolder(id: String, path: String, uri: String? = null): String? {
        if (!id.matches(Regex("[A-Za-z0-9_\\-.]{1,64}"))) {
            Saf.trace("addFolder rejected: bad id='$id'")
            return S(R.string.err_folder_id)
        }
        val dir = File(path)
        if (!dir.exists() && !dir.mkdirs()) {
            Saf.trace("addFolder mkdirs failed: $path")
            return S(R.string.err_mkdir)
        }
        if (!Saf.writable(dir.absolutePath)) {
            val reason = Saf.writableReason(dir.absolutePath)
            Saf.trace("addFolder not writable: $path reason=$reason ${Saf.permissionDiagnostic()}")
            return Saf.notWritableMessage(ctx, dir.absolutePath)
        }
        val o = JSONObject(prefs.getString("folders", "{}")!!)
        o.put(id, dir.absolutePath)
        prefs.edit().putString("folders", o.toString()).apply()
        if (uri != null) {
            val u = JSONObject(prefs.getString("folderUris", "{}")!!).put(id, uri)
            prefs.edit().putString("folderUris", u.toString()).apply()
        }
        Saf.trace("addFolder ok: id=$id path=${dir.absolutePath}")
        node.registerFolder(FolderSpec(id, dir, allowedPeers = folderAcl()[id], uri = uri)).let { wireFolder(it) }
        if (started.get()) sched.execute { watchFolders() }
        addLog(S(R.string.log_folder_added, id))
        changed()
        return null
    }

    fun folderFilters(): Map<String, Pair<List<String>, Long?>> {
        val o = JSONObject(prefs.getString("folderFilters", "{}")!!)
        return o.keys().asSequence().associateWith { k ->
            val e = o.getJSONObject(k)
            val a = e.optJSONArray("f")
            (if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }) to
                    (if (e.has("max")) e.getLong("max").takeIf { it > 0 } else null)
        }
    }

    fun setFolderFilters(id: String, filters: List<String>, maxSize: Long?) {
        val clean = filters.map { it.trim() }.filter { it.isNotEmpty() }
        val o = JSONObject(prefs.getString("folderFilters", "{}")!!)
        if (clean.isEmpty() && maxSize == null) o.remove(id)
        else o.put(id, JSONObject().put("f", org.json.JSONArray(clean)).apply { if (maxSize != null) put("max", maxSize) })
        prefs.edit().putString("folderFilters", o.toString()).apply()
        runCatching { node.setFolderFilters(id, clean, maxSize) }
        addLog(S(R.string.log_filters_updated, id,
            if (clean.isEmpty()) S(R.string.filters_none) else S.plural(R.plurals.filters_rules, clean.size, clean.size)) +
                (maxSize?.let { S(R.string.log_filters_max, human(it)) } ?: ""))
        changed()
    }

    fun removeFolder(id: String) {
        val o = JSONObject(prefs.getString("folders", "{}")!!)
        o.remove(id)
        prefs.edit().putString("folders", o.toString()).apply()
        node.engine.setEnabled(node.engine.collectionNames() - "folder:$id")
        watcher.unwatch(id)
        addLog(S(R.string.log_folder_removed, id))
        changed()
    }


    data class FolderFile(
        val path: String,
        val size: Long,
        val mtime: Long,
        val filtered: Boolean,
        val dir: Boolean = false
    )

    fun folderListDir(id: String, rel: String = ""): List<FolderFile> {
        val f = node.folders()[id] ?: return emptyList()
        val root = f.spec.root
        val dir = if (rel.isEmpty()) root else File(root, rel)
        if (!dir.isDirectory) return emptyList()
        val out = ArrayList<FolderFile>()
        val list = dir.listFiles() ?: return out
        for (child in list.sortedBy { it.name.lowercase() }) {
            val p = if (rel.isEmpty()) child.name else "$rel/${child.name}"
            if (child.name.startsWith(".localsync") || child.name.startsWith(".lstmp-")) continue
            if (child.isDirectory) out += FolderFile(p, 0, child.lastModified(), filtered = false, dir = true)
            else if (child.isFile) out += FolderFile(p, child.length(), child.lastModified(), filtered = f.retainsMissing(p))
        }
        return out
    }

    fun deleteFolderFile(id: String, path: String) {
        val f = node.folders()[id] ?: return
        val target = File(f.spec.root, path)
        if (!target.absolutePath.startsWith(f.spec.root.absolutePath + File.separator)) return
        val ok = try {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        } catch (e: Exception) { false }
        if (ok) {
            addLog(S(R.string.log_folder_file_deleted, id, path))
            kick()
            changed()
        }
    }

    fun blockFolderFile(id: String, path: String) {
        val cur = folderFilters()[id]?.first.orEmpty().toMutableList()
        val name = path.substringAfterLast('/')
        val rule = if (path.contains('/')) "/$path" else name
        if (rule !in cur) {
            cur += rule
            setFolderFilters(id, cur, folderFilters()[id]?.second)
            addLog(S(R.string.log_folder_file_blocked, id, path))
        }
    }

    fun unblockFolderFile(id: String, path: String) {
        val cur = folderFilters()[id]?.first.orEmpty()
        val name = path.substringAfterLast('/')
        val anchored = "/$path"
        val regex = Regex("^(?:.*/)?${Regex.escape(name)}$")
        val final = cur.filterNot { cand ->
            cand == anchored || cand == name || regex.matches(cand.removePrefix("/"))
        }
        if (final.size != cur.size) {
            setFolderFilters(id, final, folderFilters()[id]?.second)
            addLog(S(R.string.log_folder_file_unblocked, id, path))
        }
    }

    fun editFolder(oldId: String, newId: String, newPath: String, newUri: String?): String? {
        val currentPath = JSONObject(prefs.getString("folders", "{}")!!).optString(oldId)
        if (oldId == newId && currentPath == File(newPath).absolutePath) return null
        if (!newId.matches(Regex("[A-Za-z0-9_\\-.]{1,64}"))) return S(R.string.err_folder_id)
        val dir = File(newPath)
        if (!dir.exists() && !dir.mkdirs()) return S(R.string.err_mkdir)
        if (!Saf.writable(dir.absolutePath)) return Saf.notWritableMessage(ctx, dir.absolutePath)
        node.engine.setEnabled(node.engine.collectionNames() - "folder:$oldId")
        watcher.unwatch(oldId)
        val o = JSONObject(prefs.getString("folders", "{}")!!)
        if (oldId != newId) o.remove(oldId)
        o.put(newId, dir.absolutePath)
        prefs.edit().putString("folders", o.toString()).apply()
        if (newUri != null) {
            val u = JSONObject(prefs.getString("folderUris", "{}")!!).put(newId, newUri)
            prefs.edit().putString("folderUris", u.toString()).apply()
        } else if (oldId != newId) {
            val u = JSONObject(prefs.getString("folderUris", "{}")!!)
            val oldUri = u.optString(oldId)
            if (oldUri.isNotEmpty()) { u.remove(oldId); u.put(newId, oldUri) }
            prefs.edit().putString("folderUris", u.toString()).apply()
        }
        if (oldId != newId) {
            for (key in listOf("folderAcl", "folderFilters")) {
                val j = JSONObject(prefs.getString(key, "{}")!!)
                if (j.has(oldId)) {
                    val oldVal = j.get(oldId)
                    j.remove(oldId)
                    j.put(newId, oldVal)
                }
                prefs.edit().putString(key, j.toString()).apply()
            }
        }
        node.registerFolder(FolderSpec(newId, dir, allowedPeers = folderAcl()[newId],
            filters = folderFilters()[newId]?.first.orEmpty(), maxFileSize = folderFilters()[newId]?.second,
            uri = newUri ?: folderUri(newId))).let { wireFolder(it) }
        watchFolders()
        addLog(S(R.string.log_folder_edited, if (oldId == newId) newId else "$oldId → $newId"))
        changed()
        return null
    }


    fun send(d: DiscoveredDevice, files: List<File>, relPaths: List<String>? = null, group: String = ""): TransferTask? {
        if (!transferEnabled()) { UiState.toast.value = S(R.string.toast_transfer_off); return null }
        return queue.enqueueFiles(d, files, relPaths, if (relPaths.isNullOrEmpty()) "file" else "folder", group)
    }

    fun broadcast(devices: List<DiscoveredDevice>, files: List<File>, relPaths: List<String>?, text: String): String {
        val group = UUID.randomUUID().toString()
        for (d in devices) {
            if (files.isNotEmpty()) send(d, files, relPaths, group)
            if (text.isNotBlank()) sendText(d, text, group)
        }
        addLog(S.plural(R.plurals.log_broadcast, devices.size, devices.size))
        return group
    }

    fun resend(row: SentRow, devices: List<DiscoveredDevice>): String? {
        if (row.kind == "text") {
            if (row.text.isBlank()) return S(R.string.err_history_no_text)
            broadcast(devices, emptyList(), null, row.text); return null
        }
        val files = row.files
        val present = files.filter { it.isFile }
        if (present.isEmpty()) return S(R.string.err_history_files_gone)
        val rel = row.rel.takeIf { it.size == files.size }?.let { r -> files.indices.filter { files[it].isFile }.map { r[it] } }
        broadcast(devices, present, rel?.takeIf { it.any { x -> x.isNotEmpty() } }, "")
        return if (present.size < files.size) S.plural(R.plurals.err_history_some_gone, files.size - present.size, files.size - present.size) else null
    }

    fun sentHistory(): List<SentRow> = messages.sentList()
    fun clearSentHistory() = sched.execute { messages.clearSent(); changed() }


    private fun reloadReceived() {
        _received.value = messages.receivedList()
        _unread.value = messages.unreadReceived()
        changed()
    }

    private val batchCount = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()

    private fun onReceived(rf: io.localsync.send.ReceivedFile) {
        val now = System.currentTimeMillis()
        if (asleep) sched.execute { wake() } else touch()
        clearProgressNotifsOf(rf.senderId)
        val name = rf.senderName.ifEmpty { node.trustedPeers().firstOrNull { it.deviceId == rf.senderId }?.name ?: S(R.string.unknown_device) }
        val batch = rf.senderId + "|" + now / 120_000
        messages.insertReceived(ReceivedRow(0, rf.file.absolutePath, rf.file.name, rf.file.length(), rf.senderId, name, batch, now, uiVisible))
        val (n, b) = batchCount.merge(batch, 1 to rf.file.length()) { a, x -> (a.first + x.first) to (a.second + x.second) }!!
        addLog(S(R.string.log_file_received, rf.file.absolutePath))
        reloadReceived()
        if (uiVisible) UiState.successDialog.value = UiState.SuccessInfo(
            S.plural(R.plurals.notif_received_files, n, name, n), listOf(rf.file))
        Notifier.received(ctx, name, n, b)
    }

    fun markReceivedRead() = sched.execute { messages.markAllReceivedRead(); reloadReceived() }

    fun deleteReceived(r: ReceivedRow) = sched.execute {
        runCatching { File(r.path).delete() }
        messages.deleteReceived(r.id); reloadReceived()
    }

    fun removeReceivedRecord(r: ReceivedRow) = sched.execute {
        messages.deleteReceived(r.id); reloadReceived()
    }

    private fun acceptWebUpload(req: io.localsync.media.MediaServer.UploadReq): io.localsync.media.MediaServer.UploadResult {
        return try {
            if (!transferEnabled()) return io.localsync.media.MediaServer.UploadResult.fail(S(R.string.log_transfer_off, "Web"))

            val dir = inboxDir()
            var target = File(dir, req.name)
            if (target.exists()) {
                val stem = req.name.substringBeforeLast('.', req.name)
                val ext = req.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
                var i = 1
                while (true) {
                    val cand = File(dir, "$stem ($i)$ext")
                    if (!cand.exists()) { target = cand; break }
                    i++
                }
            }
            val moved = req.tmp.renameTo(target) || runCatching {
                req.tmp.copyTo(target, overwrite = true)
            }.getOrNull() != null
            if (!moved || !target.isFile) {
                runCatching { req.tmp.delete() }
                return io.localsync.media.MediaServer.UploadResult.fail("save failed")
            }
            val finalName = target.name
            val asText = target.length() in 1..(io.localsync.send.MsgPaths.MAX_TEXT) &&
                target.extension.lowercase(Locale.ROOT) in TEXT_EXTS &&
                runCatching { target.readText() }.map { t -> t.none { it.code < 9 || it.code == 11 || it.code == 12 || (it.code in 14..31) } }
                    .getOrDefault(false)
            sched.execute {
                if (asText) {
                    val text = runCatching { target.readText() }.getOrDefault("")
                    messages.insert(ChatMessage(0, "web-" + UUID.randomUUID(), 0, "web", S(R.string.sender_web),
                        "file-text", text, System.currentTimeMillis(), System.currentTimeMillis(), 1, target.absolutePath))
                    reloadChat()
                    Notifier.message(ctx, S(R.string.sender_web), text)
                } else {
                    addLog(S(R.string.log_file_received, target.absolutePath))
                    messages.insertReceived(ReceivedRow(0, target.absolutePath, finalName, target.length(),
                        "web", S(R.string.sender_web), "web|" + System.currentTimeMillis() / 120_000, System.currentTimeMillis(), uiVisible))
                    reloadReceived()
                    Notifier.received(ctx, S(R.string.sender_web), 1, target.length())
                }
            }
            io.localsync.media.MediaServer.UploadResult.ok(finalName)
        } catch (e: Exception) {
            runCatching { req.tmp.delete() }
            Log.w(TAG, "web upload failed", e)
            io.localsync.media.MediaServer.UploadResult.fail(e.message.orEmpty().take(120))
        }
    }


    private fun reloadChat() { _chat.value = messages.recent(); changed() }

    fun sendText(d: DiscoveredDevice, text: String, group: String = "") {
        if (!transferEnabled()) { UiState.toast.value = S(R.string.toast_transfer_off); return }
        val type = if (LINK.containsMatchIn(text.trim()) && text.trim().none { it.isWhitespace() }) "link" else "text"
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        messages.insert(ChatMessage(0, msgId, 1, d.deviceId, d.alias, type, text, now, now, state = 0))
        reloadChat()
        queue.enqueueText(d, text, type, msgId, group)
    }

    fun deleteMessage(m: ChatMessage) = sched.execute { messages.delete(m.id); reloadChat() }

    private fun onMessage(m: IncomingMessage) {
        val name = m.senderName.ifEmpty { node.trustedPeers().firstOrNull { it.deviceId == m.senderId }?.name ?: S(R.string.unknown_device) }
        val id = messages.insert(ChatMessage(0, m.msgId, 0, m.senderId, name, m.type, m.text,
            if (m.ts > 0) m.ts else System.currentTimeMillis(), System.currentTimeMillis(), 1, m.path))
        if (id < 0) return
        addLog(S(R.string.log_text_received, name))
        reloadChat()
        Notifier.message(ctx, name, m.text)
    }

    fun setInbox(path: String?) {
        if (path == null) settings.reset(SettingsRegistry.inbox) else settings.set(SettingsRegistry.inbox, path)
        node.inbox = inboxDir(); changed()
    }

    fun customInbox(): String? = settings[SettingsRegistry.inbox].ifEmpty { null }

    fun inboxDir(): File {
        customInbox()?.let { p -> val f = File(p); if ((f.isDirectory || f.mkdirs()) && f.canWrite()) return f }
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "localsync")
        if ((pub.isDirectory || pub.mkdirs()) && pub.canWrite()) return pub
        return File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "localsync").apply { mkdirs() }
    }

    fun transferEnabled(): Boolean = settings[SettingsRegistry.transferEnabled]
    fun syncEnabled(): Boolean = settings[SettingsRegistry.syncEnabled]
    fun setTransferEnabled(on: Boolean) = settings.set(SettingsRegistry.transferEnabled, on)
    fun setSyncEnabled(on: Boolean) = settings.set(SettingsRegistry.syncEnabled, on)

    private fun askUser(offer: IncomingOffer, reply: (Boolean) -> Unit) {
        if (asleep) sched.execute { wake() } else touch()
        node.inbox = inboxDir()
        if (!transferEnabled()) {
            addLog(S(R.string.log_transfer_off, offer.senderName))
            reply(false); return
        }
        if (offer.paired && node.isTrusted(offer.senderId)) {
            addLog(S(R.string.log_offer_auto_accepted, offer.senderName))
            reply(true); return
        }
        if (offer.isText && offer.paired) { reply(true); return }
        when (settings[SettingsRegistry.confirmPolicy]) {
            "reject" -> { addLog(S(R.string.log_offer_auto_rejected, offer.senderName)); reply(false); return }
            "auto_paired" -> if (offer.paired) { addLog(S(R.string.log_offer_auto_accepted, offer.senderName)); reply(true); return }
        }
        if (!uiVisible) {
            addLog(S(R.string.log_offer_notified, offer.senderName))
            Notifier.offer(ctx, offer.senderName, if (offer.isText) S(R.string.offer_desc_text)
                else S.plural(R.plurals.offer_desc_files, offer.files.size, offer.files.size, human(offer.files.sumOf { it.size })))
        }
        val done = AtomicBoolean(false)
        lateinit var req: OfferRequest
        req = OfferRequest(offer) { yes ->
            if (done.compareAndSet(false, true)) {
                _offers.update { it - req }
                reply(yes)
                changed()
            }
        }
        _offers.update { it + req }
        changed()
        sched.schedule({ req.answer(false) }, 60, TimeUnit.SECONDS)
    }


    fun rename(name: String) {
        node.name = name
        settings.set(SettingsRegistry.deviceName, name)
        changed()
    }


    fun avatarToken(): String {
        val t = AvatarStore.token(ctx) ?: return ""
        return if (settings[SettingsRegistry.avatarShare]) t else ""
    }

    private fun applyAvatar() {
        node.avatar = avatarToken()
        if (node.discovery != null) refreshDiscovery()
        changed()
    }

    fun notePeerAvatar(deviceId: String, avatar: String) {
        if (avatar.isBlank()) return
        runCatching { node.updatePeerAvatar(deviceId, avatar) }
        val d = device(deviceId)
        if (d == null || !avatar.startsWith(AvatarStore.PREFIX_IMG)) return
        if (AvatarStore.peerCache(ctx, deviceId)?.isFile == true) return
        lane(deviceId).execute {
            AvatarStore.fetchPeer(ctx, deviceId, d.baseUrl, avatar, node.paths.avatar)
            sched.execute { changed() }
        }
    }

    private fun peerAvatar(peerId: String, av: String) {
        notePeerAvatar(peerId, av)
        changed()
    }
    fun setAvatarEmoji(emoji: String) {
        AvatarStore.setEmoji(ctx, emoji)
        applyAvatar()
    }

    fun setAvatarImage(src: java.io.InputStream) {
        AvatarStore.setCustom(ctx, src)
        applyAvatar()
    }

    fun clearAvatar() {
        AvatarStore.clearCustom(ctx)
        applyAvatar()
    }

    private fun peerLabel(n: String) = n.ifEmpty { S(R.string.peer_device) }

    fun debug(s: String) {
        Log.d(TAG, s)
        if (runCatching { settings[SettingsRegistry.verboseLog] }.getOrDefault(false)) addLog("[debug] $s")
    }

    fun exportDiagnostics(version: String): File {
        val cfg = node.currentConfig()
        val o = JSONObject()
            .put("app", "localsync").put("version", version).put("sdk", Build.VERSION.SDK_INT).put("model", Build.MODEL ?: "")
            .put("time", System.currentTimeMillis())
            .put("settings", settings.export())
            .put("core", JSONObject().put("windowAdaptive", cfg.windowAdaptive).put("blockWindow", cfg.window)
                .put("compression", cfg.compression).put("maxConnections", cfg.maxConnections).put("rateBps", cfg.rateBps)
                .put("quota", JSONObject().put("maxFiles", cfg.quota.maxFiles).put("maxFileUnpaired", cfg.quota.maxFileUnpaired)
                    .put("maxSessionUnpaired", cfg.quota.maxSessionUnpaired).put("sessionsPerSender", cfg.quota.sessionsPerSender)
                    .put("maxSessions", cfg.quota.maxSessions)))
            .put("protocol", JSONObject().put("version", io.localsync.net.SyncPaths.PROTOCOL)
                .put("caps", org.json.JSONArray(io.localsync.net.SyncPaths.CAPS)))
.put("peers", node.trustedPeers().size).put("folders", folderConfigs().size)
             .put("identity", JSONObject()
                 .put("deviceId", node.deviceId)
                 .put("fingerprint", node.identity.fingerprint)
                 .put("deviceIdIsFingerprint", node.deviceId == node.identity.fingerprint)
                 .put("pubTail", node.identity.publicB64.takeLast(16)))
             .put("peerList", org.json.JSONArray(node.trustedPeers().map { p ->
                 JSONObject().put("id", p.deviceId).put("name", p.name)
                     .put("fp", p.fingerprint).put("trusted", p.trusted)
                     .put("selfRecord", p.deviceId == node.deviceId || p.fingerprint == node.identity.fingerprint)
             }))
             .put("storage", JSONObject()
                 .put("allFiles", Saf.hasAllFiles())
                 .put("inbox", runCatching { inboxDir().absolutePath }.getOrElse { "<err>" })
                 .put("trace", org.json.JSONArray(Saf.traceSnapshot())))
             .put("log", org.json.JSONArray(synchronized(log) { log.toList() }))
        val dir = File(ctx.cacheDir, "diag").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "localsync-diag-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.json")
        f.writeText(o.toString(2))
        return f
    }

    fun localAddress(): String {
        val ip = runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            // Prefer LAN interfaces: skip VPN/tun and cellular that peers cannot reach.
            val lan = ifaces.filter { n -> n.name.startsWith("wlan") || n.name.startsWith("eth") || n.name.startsWith("ap") }
            val pick = (lan + ifaces).flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
            pick?.hostAddress
        }.getOrNull() ?: "?"
        return "$ip:${node.port}"
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    fun exportBackup(out: java.io.File, password: String): Backup.Summary =
        Backup.export(ctx, this, out, password)

    fun resetSyncCache(): Int {
        val n = node.resetFolderLocalState()
        addLog(S(R.string.log_sync_cache_reset, n))
        runCatching { node.engine.scan() }
        changed()
        return n
    }

    fun restoreBackup(src: java.io.File, password: String): Boolean {
        val payload = runCatching { Backup.peek(src, password) }.getOrElse { e ->
            val msg = when {
                e is IllegalArgumentException && e.message?.contains("wrong password") == true ->
                    S(R.string.restore_wrong_password)
                e is IllegalArgumentException && e.message?.contains("not a LocalSync backup") == true ->
                    S(R.string.restore_not_backup)
                e is IllegalArgumentException && e.message?.contains("corrupted") == true ->
                    S(R.string.restore_corrupted)
                else -> e.message.orEmpty()
            }
            UiState.lastRestoreError = msg
            addLog(S(R.string.log_restore_bad_file, msg))
            return false
        }
        val fp = payload.optJSONObject("identity")?.optString("fingerprint").orEmpty()
        val expectFp = node.identity.fingerprint
        addLog(S(R.string.log_restore_fp, fp.ifEmpty { "?" }, expectFp))

        runCatching {
            val rb = java.io.File(ctx.cacheDir, "restore-rollback").apply { mkdirs() }
            rb.listFiles()?.forEach { it.delete() }
            exportBackup(java.io.File(rb, "before-restore.lsbk"), "rollback-" + System.currentTimeMillis())
        }

        val oldSelfId = node.deviceId
        runCatching { stopAllForRestore() }
        return runCatching {
            Backup.apply(ctx, payload, oldSelfId)
            val n = runCatching { node.resetFolderLocalState() }.getOrDefault(0)
            if (n > 0) addLog(S(R.string.log_sync_cache_reset, n))
            addLog(S(R.string.log_restore_ok))
            true
        }.getOrElse { e ->
            val msg = e.message ?: e.javaClass.simpleName
            UiState.lastRestoreError = msg
            addLog(S(R.string.log_restore_failed, msg))
            false
        }
    }

    private fun stopAllForRestore() {
        runCatching { stopMedia(silent = true) }
        runCatching { media.stop() }
        runCatching { node.stop() }
        runCatching { messages.close() }
        runCatching { syncStore.closeQuietly() }
        runCatching { LocalSyncApp.settings.close() }
    }

    fun addLog(s: String) {
        synchronized(log) {
            log.add(0, "${Fmt.time()}  $s")
            while (log.size > 100) log.removeAt(log.size - 1)
        }
        changed()
    }

    private fun eventLine(peer: String, ev: io.localsync.net.SyncSession.FileEvent): String =
        "⇄ $peer  " + when (ev.action) {
            "downloaded" -> S(R.string.log_sync_file_down, ev.folder, ev.path)
            "uploaded" -> S(R.string.log_sync_file_up, ev.folder, ev.path)
            "deleted" -> S(R.string.log_sync_file_del, ev.folder, ev.path)
            else -> S(R.string.log_sync_file_del_up, ev.folder, ev.path)
        }

    private fun changed() {
        _tick.update { it + 1 }
        listeners.forEach { runCatching { it() } }
    }


    init {
        when {
            keys.identityReset -> addLog(S(R.string.log_identity_reset, node.identity.fingerprint.take(8)))
            keys.migrated -> addLog(S(R.string.log_identity_migrated, node.identity.fingerprint.take(8)))
            keys.migrationError != null -> addLog(S(R.string.log_identity_migrate_failed, keys.migrationError?.message.orEmpty()))
        }
        runCatching {
            val selves = Backup.selfHistory(ctx) + node.deviceId + node.identity.fingerprint
            val dropped = (node.forgetSelfRecords(node.identity.fingerprint, node.identity.publicB64) +
                    selves.filter { it.isNotEmpty() }.flatMap { id ->
                        if (node.trustedPeers().any { it.deviceId == id }) {
                            runCatching { node.unpair(id) }.let { listOf(id) }
                        } else emptyList()
                    }).distinct()
            if (dropped.isNotEmpty()) {
                addLog(S(R.string.log_self_records_dropped, dropped.size))
            }
        }
        node.syncBudgetMs = syncBudgetMs()
        applySettings()
        settingsScope.launch { settings.values.collect { applySettings() } }
    }

    companion object {
        const val TAG = "localsync"
        const val PORT = 53318
        const val PORT_RETRIES = 16
        val MEDIA_FALLBACK_PORTS = listOf(47321, 47322, 47323, 53319, 45007, 45123, 48021, 51234)
        const val LANES = 4
        const val BG_RATE_MB = 5
        val LINK = Regex("^(https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
        val TEXT_EXTS = setOf("txt", "md", "log", "json", "csv", "xml", "yml", "yaml", "ini", "srt", "vtt", "kt", "py", "js", "html", "css", "sh")
    }
}
