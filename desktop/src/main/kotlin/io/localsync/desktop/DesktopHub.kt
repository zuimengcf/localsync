package io.localsync.desktop

import com.google.gson.GsonBuilder
import io.localsync.LocalSyncNode
import io.localsync.crypto.FileKeyProvider
import io.localsync.crypto.PendingPairing
import io.localsync.discovery.DiscoveredDevice
import io.localsync.discovery.MulticastDiscovery
import io.localsync.files.FolderSpec
import io.localsync.media.MediaServer
import io.localsync.net.PeerAddr
import io.localsync.send.IncomingMessage
import io.localsync.send.IncomingOffer
import io.localsync.send.ReceivedFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DesktopSettings(
    var deviceName: String = "",
    var inbox: String = "",
    var folders: MutableList<FolderEntry> = ArrayList(),
    var autoAcceptPaired: Boolean = false,
    var syncIntervalSec: Int = 60,
    var known: MutableMap<String, String> = LinkedHashMap(),
    var windowAdaptive: Boolean = true,
    var window: Int = 4,
    var compression: Boolean = true,
    var maxConnections: Int = 32,
    var rateMbps: Int = 0,
    var deviceType: String = "desktop",
    var localSendCompat: Boolean = true,
    var localSendAutoAccept: Boolean = false,
    var idleTimeoutMin: Int = 0,
    var mediaEnabled: Boolean = false,
    var mediaPort: Int = 0,
    var mediaToken: String = ""
)

data class FolderEntry(
    val id: String = "",
    val path: String = "",
    var allowedPeers: MutableList<String> = ArrayList(),
    var filters: MutableList<String> = ArrayList(),
    var maxFileSizeMb: Int = 0
)

data class ChatLine(val id: String, val peerId: String, val peerName: String, val text: String, val ts: Long, val outgoing: Boolean, var state: String = "")

data class Transfer(val id: String, val peerName: String, val label: String, val total: Long, val done: Long, val state: String, val error: String? = null)

data class PeerView(
    val deviceId: String, val name: String, val fingerprint: String,
    val online: DiscoveredDevice?, val paired: Boolean, val manualUrl: String?
) {
    val baseUrl: String? get() = online?.baseUrl ?: manualUrl
}

class DesktopHub(val dataDir: File, private val requestedPort: Int) {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val settingsFile = File(dataDir, "settings.json")
    val settings: DesktopSettings = runCatching { gson.fromJson(settingsFile.readText(), DesktopSettings::class.java) }.getOrNull()
        ?: DesktopSettings()

    val store = JdbcSyncStore(File(dataDir, "localsync.db"))
    val keys = FileKeyProvider(File(dataDir, "identity.json"))
    val node = LocalSyncNode(
        store, settings.deviceName.ifBlank { defaultName() },
        logger = { m, e -> if (verbose) System.err.println("[localsync] $m" + (e?.let { " : $it" } ?: "")) },
        keyProvider = keys
    )

    private val ops = Executors.newFixedThreadPool(4) { Thread(it, "localsync-op").apply { isDaemon = true } }
    private val sched = Executors.newSingleThreadScheduledExecutor { Thread(it, "localsync-sched").apply { isDaemon = true } }
    private val busy = ConcurrentHashMap.newKeySet<String>()

    val tick = MutableStateFlow(0L)
    private val _peers = MutableStateFlow<List<PeerView>>(emptyList())
    val peers: StateFlow<List<PeerView>> = _peers
    private val _pairings = MutableStateFlow<List<PendingPairing>>(emptyList())
    val pairings: StateFlow<List<PendingPairing>> = _pairings

    class OfferRequest(val offer: IncomingOffer, val at: Long, val answer: (Boolean) -> Unit)
    private val _offers = MutableStateFlow<List<OfferRequest>>(emptyList())
    val offers: StateFlow<List<OfferRequest>> = _offers
    private val _chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val chat: StateFlow<List<ChatLine>> = _chat
    private val _received = MutableStateFlow<List<ReceivedFile>>(emptyList())
    val received: StateFlow<List<ReceivedFile>> = _received
    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    @Volatile var verbose = false
    @Volatile var headless = false

    private val chatFile = File(dataDir, "messages.json")

    init {
        dataDir.mkdirs()
        runCatching { java.nio.file.Files.setPosixFilePermissions(dataDir.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")) }
        node.inbox = inboxDir()
        node.tempDir = File(dataDir, "tmp").apply { mkdirs() }
        node.mediaPortProvider = { if (media.isRunning) media.port else 0 }
        node.mediaTokenProvider = { mediaToken() }
        node.onIncomingTraffic = { onActivity() }
        applyNodeConfig()
        node.onIncomingOfferAsync = { offer, answer -> onOffer(offer, answer) }
        node.onPairingRequest = { p ->
            addLog(T.f("配对请求：%s，配对码 %s", "Pairing request from %s, code %s", label(p.peerName), p.code))
            _pairings.update { l -> l.filter { it.peerId != p.peerId } + p }
        }
        node.onMessage = { m -> onMessage(m) }
        node.onFileReceivedFrom = { rf ->
            _received.update { (listOf(rf) + it).take(500) }
            addLog(T.f("收到文件 %s（来自 %s）", "Received %s from %s", rf.relPath.ifEmpty { rf.file.name }, label(rf.senderName)))
        }
        loadChat()
        node.messageSeen = { peer, id -> _chat.value.any { !it.outgoing && it.peerId == peer && it.id == id } }
        settings.folders.forEach { f -> runCatching { registerFolder(f) }.onFailure { addLog("folder ${f.id}: ${it.message}") } }
    }

    fun start() {
        try {
            node.start(requestedPort, listOf(MulticastDiscovery()))
        } catch (e: Exception) {
            node.stop()
            try {
                node.start(requestedPort, emptyList())
                addLog(T.f("局域网发现不可用（%s），只能按地址添加设备", "LAN discovery unavailable (%s); add devices by address", e.message ?: ""))
            } catch (e2: Exception) {
                node.stop()
                addLog(T.f("端口 %d 被占用，改用随机端口", "Port %d busy, using a random port", requestedPort))
                runCatching { node.start(0, listOf(MulticastDiscovery())) }.onFailure { node.stop(); node.start(0, emptyList()) }
            }
        }
        node.discovery?.addListener { refreshPeers() }
        addLog(T.f("已启动：%s · 端口 %d · 指纹 %s", "Started: %s · port %d · fingerprint %s", node.name, node.port, node.identity.fingerprint))
        refreshPeers()
        sched.scheduleWithFixedDelay({ runCatching { refreshPeers(); expireOffers() } }, 2, 2, TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ runCatching { syncAll(auto = true) } }, 5, settings.syncIntervalSec.coerceIn(15, 3600).toLong(), TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ reprobeKnown() }, 3, 120, TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ runCatching { node.collectGarbage() } }, 1, 24, TimeUnit.HOURS)
        sched.scheduleWithFixedDelay({ runCatching { idleTick() } }, 60, 60, TimeUnit.SECONDS)
        applyMedia()
    }

    fun stop() {
        runCatching { node.stop() }
        sched.shutdownNow(); ops.shutdownNow()
        store.close()
    }


    fun refreshPeers() {
        val found = node.discovery?.devices().orEmpty().associateBy { it.deviceId }
        val trusted = node.trustedPeers()
        val tIds = trusted.map { it.deviceId }.toSet()
        val l = ArrayList<PeerView>()
        trusted.forEach { t -> l += PeerView(t.deviceId, t.name, t.fingerprint, found[t.deviceId], true, settings.known[t.deviceId]) }
        found.values.filter { it.deviceId !in tIds }.forEach { d -> l += PeerView(d.deviceId, d.alias, d.fingerprint, d, false, settings.known[d.deviceId]) }
        _peers.value = l.sortedWith(compareBy({ !it.paired }, { it.online == null }, { it.name.lowercase() }))
    }

    private fun reprobeKnown() {
        val online = node.discovery?.devices().orEmpty().map { it.deviceId }.toSet()
        settings.known.filterKeys { it !in online }.forEach { (_, url) -> runCatching { probe(url, quiet = true) } }
    }

    fun probe(addr: String, quiet: Boolean = false): DiscoveredDevice? {
        val url = normalizeUrl(addr) ?: return null
        val info = runCatching { node.fetchInfo(url) }.getOrElse {
            if (!quiet) addLog(T.f("连接不到 %s：%s", "Cannot reach %s: %s", url, it.message ?: "")); return null
        }
        val u = java.net.URI(url)
        val d = DiscoveredDevice(info.deviceId, info.name, info.fingerprint, info.pub, u.host, if (u.port > 0) u.port else info.port,
            System.currentTimeMillis(), "manual")
        node.discovery?.found(d)
        settings.known[d.deviceId] = d.baseUrl; saveSettings()
        refreshPeers()
        return d
    }

    fun addByAddress(addr: String) = ops.execute {
        val d = probe(addr) ?: return@execute
        addLog(T.f("已添加 %s", "Added %s", d.alias))
        if (node.trustedPeers().none { it.deviceId == d.deviceId }) pair(d.baseUrl)
    }

    fun pair(baseUrl: String) = ops.execute {
        runCatching { node.startPairing(baseUrl) }
            .onSuccess { p ->
                addLog(T.f("已向 %s 发起配对，配对码 %s", "Pairing with %s, code %s", label(p.peerName), p.code))
                _pairings.update { l -> l.filter { it.peerId != p.peerId } + p }
            }
            .onFailure { addLog(T.f("配对失败：%s", "Pairing failed: %s", it.message ?: "")) }
    }

    fun confirmPairing(p: PendingPairing, acceptKeyChange: Boolean) = ops.execute {
        _pairings.update { l -> l.filter { it.peerId != p.peerId } }
        runCatching { node.confirmPairing(p.peerId, acceptKeyChange) }
            .onSuccess { t ->
                addLog(T.f("已与 %s 配对（#%s）", "Paired with %s (#%s)", label(t.name), t.fingerprint.take(8)))
                refreshPeers()
                node.discovery?.devices()?.firstOrNull { it.deviceId == t.deviceId }?.let { syncOne(PeerAddr(it.baseUrl, it.deviceId), t.name) }
            }
            .onFailure { addLog(T.f("配对未完成：%s", "Pairing not completed: %s", it.message ?: "")) }
    }

    fun rejectPairing(p: PendingPairing) {
        _pairings.update { l -> l.filter { it.peerId != p.peerId } }
        node.rejectPairing(p.peerId)
    }

    fun unpair(peerId: String) = ops.execute {
        node.unpair(peerId); settings.known.remove(peerId); saveSettings(); refreshPeers()
    }


    fun syncAll(auto: Boolean = false) {
        if (node.folders().isEmpty()) return
        val trusted = node.trustedPeers().associateBy { it.deviceId }
        _peers.value.filter { it.paired && it.baseUrl != null }.forEach { p ->
            ops.execute { syncOne(PeerAddr(p.baseUrl!!, p.deviceId), trusted[p.deviceId]?.name ?: p.name, quiet = auto) }
        }
    }

    private fun syncOne(peer: PeerAddr, name: String, quiet: Boolean = false) {
        if (!busy.add("sync:" + peer.deviceId)) return
        try {
            val r = node.syncWith(peer)
            val moved = r.pulled + r.pushed + r.blocksIn + r.blocksOut
            if (!quiet || moved > 0) addLog(T.f("与 %s 同步：拉 %d / 推 %d 条，收 %d / 发 %d 块，待落地 %d",
                "Synced with %s: pulled %d / pushed %d ops, %d blocks in / %d out, %d pending",
                label(name), r.pulled, r.pushed, r.blocksIn, r.blocksOut, r.filesPending))
        } catch (e: Exception) {
            if (!quiet) addLog(T.f("与 %s 同步失败：%s", "Sync with %s failed: %s", label(name), e.message ?: e.javaClass.simpleName))
        } finally {
            busy.remove("sync:" + peer.deviceId)
        }
    }

    fun addFolder(id: String, dir: File): String? {
        val cleanId = id.trim()
        if (!Regex("[A-Za-z0-9._-]{1,64}").matches(cleanId)) return T.s("文件夹 ID 只能用字母、数字、. _ -", "Folder ID may only contain letters, digits, . _ -")
        if (settings.folders.any { it.id == cleanId }) return T.s("这个 ID 已存在", "This ID already exists")
        if (!dir.isDirectory && !dir.mkdirs()) return T.s("目录不存在且无法创建", "Directory does not exist and cannot be created")
        return runCatching {
            node.registerFolder(FolderSpec(cleanId, dir))
            settings.folders.add(FolderEntry(cleanId, dir.absolutePath)); saveSettings()
            addLog(T.f("已添加同步文件夹 %s → %s", "Added sync folder %s → %s", cleanId, dir.absolutePath))
            tick.update { it + 1 }
            ops.execute { syncAll() }
            null
        }.getOrElse { it.message ?: "error" }
    }

    fun removeFolder(id: String) {
        settings.folders.removeIf { it.id == id }; saveSettings()
        addLog(T.f("已移除同步文件夹 %s（重启后生效，磁盘文件不删除）", "Removed folder %s (takes effect after restart; files on disk are kept)", id))
        tick.update { it + 1 }
    }


    fun sendFiles(p: PeerView, files: List<File>) {
        val url = p.baseUrl ?: return addLog(T.s("对方不在线", "Device is offline"))
        val all = ArrayList<File>(); val rel = ArrayList<String>()
        files.forEach { f ->
            if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { c ->
                all += c; rel += f.name + "/" + c.relativeTo(f).invariantSeparatorsPath
            } else if (f.isFile) { all += f; rel += "" }
        }
        if (all.isEmpty()) return
        val id = UUID.randomUUID().toString()
        val total = all.sumOf { it.length() }
        val label = if (all.size == 1) all[0].name else T.f("%d 个文件", "%d files", all.size)
        putTransfer(Transfer(id, p.name, label, total, 0, "waiting"))
        ops.execute {
            putTransfer(Transfer(id, p.name, label, total, 0, "sending"))
            runCatching {
                node.sendFiles(PeerAddr(url, p.deviceId), all, p.online?.pub, if (rel.any { it.isNotEmpty() }) rel else null,
                    progress = { done, tot -> putTransfer(Transfer(id, p.name, label, tot, done, "sending")) })
            }.onSuccess { r ->
                putTransfer(Transfer(id, p.name, label, total, if (r.accepted) total else 0, if (r.accepted) "done" else "rejected"))
                addLog(if (r.accepted) T.f("已发送 %s 给 %s", "Sent %s to %s", label, label(p.name)) else T.f("%s 拒绝了接收", "%s declined", label(p.name)))
            }.onFailure { e ->
                putTransfer(Transfer(id, p.name, label, total, 0, "failed", e.message))
                addLog(T.f("发送给 %s 失败：%s", "Sending to %s failed: %s", label(p.name), e.message ?: ""))
            }
        }
    }

    fun sendText(p: PeerView, text: String) {
        val url = p.baseUrl ?: return addLog(T.s("对方不在线", "Device is offline"))
        if (text.isBlank()) return
        val line = ChatLine(UUID.randomUUID().toString(), p.deviceId, p.name, text, System.currentTimeMillis(), true, "sending")
        _chat.update { listOf(line) + it }
        ops.execute {
            val st = runCatching { node.sendText(PeerAddr(url, p.deviceId), text, peerPub = p.online?.pub, msgId = line.id) }
                .fold({ if (it.delivered) "sent" else "rejected" }, { e -> addLog(T.f("文字发送失败：%s", "Text not sent: %s", e.message ?: "")); "failed" })
            _chat.update { l -> l.map { if (it.id == line.id) it.copy(state = st) else it } }
            saveChat()
        }
    }

    fun clearTransfers() = _transfers.update { l -> l.filter { it.state == "sending" || it.state == "waiting" } }

    private fun putTransfer(t: Transfer) = _transfers.update { l -> if (l.any { it.id == t.id }) l.map { if (it.id == t.id) t else it } else listOf(t) + l }


    private fun onOffer(offer: IncomingOffer, answer: (Boolean) -> Unit) {
        if (offer.paired && settings.autoAcceptPaired) { answer(true); return }
        if (headless) {
            answer(false); addLog(T.f("无界面模式：拒绝来自 %s 的快传", "Headless: declined transfer from %s", label(offer.senderName))); return
        }
        _offers.update { it + OfferRequest(offer, System.currentTimeMillis(), answer) }
        addLog(T.f("%s 想发送 %d 个文件", "%s wants to send %d file(s)", label(offer.senderName), offer.files.size))
    }

    fun answerOffer(r: OfferRequest, accept: Boolean) {
        _offers.update { l -> l.filter { it !== r } }
        runCatching { r.answer(accept) }
    }

    private fun expireOffers() {
        val cut = System.currentTimeMillis() - 60_000
        val old = _offers.value.filter { it.at < cut }
        if (old.isEmpty()) return
        old.forEach { runCatching { it.answer(false) } }
        _offers.update { l -> l.filter { it.at >= cut } }
    }

    private fun onMessage(m: IncomingMessage) {
        if (_chat.value.any { !it.outgoing && it.peerId == m.senderId && it.id == m.msgId }) return
        _chat.update { listOf(ChatLine(m.msgId, m.senderId, m.senderName, m.text, m.ts, false)) + it }
        addLog(T.f("收到 %s 的文字", "Text from %s", label(m.senderName)))
        saveChat()
    }

    fun inboxDir(): File = File(settings.inbox.ifBlank { defaultInbox().absolutePath }).apply { mkdirs() }

    fun setInbox(dir: File) { settings.inbox = dir.absolutePath; saveSettings(); node.inbox = inboxDir(); tick.update { it + 1 } }

    fun rename(name: String) {
        if (name.isBlank()) return
        node.name = name.trim(); settings.deviceName = name.trim(); saveSettings(); tick.update { it + 1 }
    }

    fun setAutoAccept(v: Boolean) { settings.autoAcceptPaired = v; saveSettings(); tick.update { it + 1 } }

    // advanced transport, LocalSend options, idle sleep, media server
    val media = MediaServer(
        roots = { settings.folders.map { MediaServer.Root(it.id, File(it.path)) } },
        token = { mediaToken() },
        idleMinutes = { 10 },
        logger = { m, e -> if (verbose) System.err.println("[media] $m" + (e?.let { " : $it" } ?: "")) }
    )

    private fun mediaToken(): String = settings.mediaToken.trim().ifEmpty { node.identity.fingerprint }

    fun applyNodeConfig() {
        node.reconfigure(io.localsync.NodeConfig(
            windowAdaptive = settings.windowAdaptive,
            window = settings.window,
            compression = settings.compression,
            maxConnections = settings.maxConnections,
            rateBps = settings.rateMbps.takeIf { it > 0 }?.let { it.toLong() * 1_000_000L }))
        node.localSendDeviceType = settings.deviceType.trim().ifEmpty { "desktop" }
        node.localSendCompat = settings.localSendCompat
        node.localSendAutoAccept = settings.localSendAutoAccept
    }

    fun setAdvanced(windowAdaptive: Boolean, window: Int, compression: Boolean, maxConnections: Int, rateMbps: Int) {
        settings.windowAdaptive = windowAdaptive
        settings.window = window.coerceIn(1, 16)
        settings.compression = compression
        settings.maxConnections = maxConnections.coerceIn(1, 256)
        settings.rateMbps = rateMbps.coerceIn(0, 10_000)
        applyNodeConfig(); saveSettings(); tick.update { it + 1 }
        addLog(T.f("传输参数已更新：自适应窗口=%s 窗口=%d 压缩=%s 最大连接=%d 限速=%s",
            "Transfer settings updated: adaptive window=%s window=%d compression=%s maxConn=%d rate=%s",
            windowAdaptive, settings.window, compression, settings.maxConnections,
            if (settings.rateMbps > 0) "${settings.rateMbps}MB/s" else "off"))
    }

    fun setLocalSend(compat: Boolean, autoAccept: Boolean, deviceType: String) {
        settings.localSendCompat = compat
        settings.localSendAutoAccept = autoAccept
        settings.deviceType = deviceType.trim().ifEmpty { "desktop" }
        applyNodeConfig(); saveSettings(); tick.update { it + 1 }
    }

    @Volatile private var asleep = false
    @Volatile private var lastActivityAt = System.currentTimeMillis()
    fun isAsleep(): Boolean = asleep

    fun setIdleTimeoutMin(min: Int) {
        settings.idleTimeoutMin = min.coerceIn(0, 10080)
        lastActivityAt = System.currentTimeMillis()
        if (asleep) wake()
        saveSettings(); tick.update { it + 1 }
    }

    private fun onActivity() {
        lastActivityAt = System.currentTimeMillis()
        if (asleep) wake()
    }

    private fun wake() {
        asleep = false
        runCatching { node.startDiscovery() }
        runCatching { node.refreshAnnouncement() }
        addLog(T.s("收到活动，已唤醒并恢复局域网发现", "Activity detected; woke up and resumed LAN discovery"))
    }

    private fun idleTick() {
        val min = settings.idleTimeoutMin
        if (min <= 0) return
        if (asleep || System.currentTimeMillis() - lastActivityAt < min * 60_000L) return
        asleep = true
        runCatching { node.stopDiscovery() }
        addLog(T.f("空闲超过 %d 分钟，已暂停局域网发现（收到数据自动唤醒）",
            "Idle for over %d min; LAN discovery paused (wakes on any activity)", min))
    }

    fun setMedia(enabled: Boolean, port: Int, token: String) {
        settings.mediaEnabled = enabled
        settings.mediaPort = port.coerceIn(0, 65535)
        settings.mediaToken = token.trim()
        saveSettings(); applyMedia(); tick.update { it + 1 }
    }

    fun applyMedia() {
        runCatching {
            if (settings.mediaEnabled && !media.isRunning) {
                media.start(if (settings.mediaPort in 1..65535) settings.mediaPort else 0)
                addLog(T.f("媒体服务已启动，端口 %d", "Media server started on port %d", media.port))
            } else if (!settings.mediaEnabled && media.isRunning) {
                media.stop()
                addLog(T.s("媒体服务已停止", "Media server stopped"))
            }
            node.refreshAnnouncement()
        }.onFailure { addLog(T.f("媒体服务出错：%s", "Media server error: %s", it.message ?: "")) }
    }

    fun mediaUrl(): String? = if (!media.isRunning) null else "http://${lanIp()}:${media.port}/"
    fun lanIp(): String = runCatching {
        java.net.DatagramSocket().use { s -> s.connect(java.net.InetAddress.getByName("10.255.255.255"), 1); s.localAddress.hostAddress }
    }.getOrNull()?.takeIf { it != "0.0.0.0" }
        ?: runCatching { java.net.InetAddress.getLocalHost().hostAddress }.getOrDefault("?")

    private fun registerFolder(f: FolderEntry) {
        node.registerFolder(FolderSpec(f.id, File(f.path),
            allowedPeers = f.allowedPeers.takeIf { it.isNotEmpty() }?.toSet(),
            filters = f.filters,
            maxFileSize = f.maxFileSizeMb.takeIf { it > 0 }?.let { it.toLong() shl 20 }))
    }

    fun setFolderRules(id: String, allowedPeers: List<String>, filters: List<String>, maxFileSizeMb: Int) {
        val f = settings.folders.firstOrNull { it.id == id } ?: return
        f.allowedPeers = allowedPeers.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        f.filters = filters.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        f.maxFileSizeMb = maxFileSizeMb.coerceIn(0, 1_000_000)
        runCatching {
            node.setFolderAccess(id, f.allowedPeers.takeIf { it.isNotEmpty() }?.toSet())
            node.setFolderFilters(id, f.filters, f.maxFileSizeMb.takeIf { it > 0 }?.let { it.toLong() shl 20 })
        }.onFailure { addLog(T.f("规则应用失败：%s", "Failed to apply rules: %s", it.message ?: "")) }
        saveSettings(); tick.update { it + 1 }
    }


    fun addLog(s: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date()) + "  " + s
        if (headless || verbose) println(line)
        _log.update { (listOf(line) + it).take(200) }
    }

    fun label(name: String) = name.ifBlank { T.s("未命名设备", "Unnamed device") }

    @Synchronized
    fun saveSettings() = runCatching { dataDir.mkdirs(); settingsFile.writeText(gson.toJson(settings)) }

    private fun loadChat() {
        runCatching {
            val arr = gson.fromJson(chatFile.readText(), Array<ChatLine>::class.java)
            _chat.value = arr.toList()
        }
    }

    @Synchronized
    private fun saveChat() = runCatching { chatFile.writeText(gson.toJson(_chat.value.take(300))) }

    companion object {
        fun defaultName(): String = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: (System.getProperty("user.name") + "-pc")

        fun defaultInbox(): File {
            val home = File(System.getProperty("user.home"))
            val dl = File(home, "Downloads")
            return File(if (dl.isDirectory) dl else home, "LocalSync")
        }

        fun defaultDataDir(): File {
            val os = System.getProperty("os.name").lowercase()
            val home = System.getProperty("user.home")
            return when {
                os.contains("win") -> File(System.getenv("APPDATA") ?: "$home\\AppData\\Roaming", "LocalSync")
                os.contains("mac") -> File(home, "Library/Application Support/LocalSync")
                else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "localsync")
            }
        }

        fun normalizeUrl(addr: String): String? {
            var a = addr.trim().removeSuffix("/")
            if (a.isEmpty()) return null
            if (a.startsWith("localsync://")) a = a.removePrefix("localsync://").substringBefore('?')
            if (!a.startsWith("http://") && !a.startsWith("https://")) a = "http://$a"
            val u = runCatching { java.net.URI(a) }.getOrNull() ?: return null
            if (u.host == null) return null
            return "http://${u.host}:${if (u.port > 0) u.port else 53317}"
        }
    }
}

object T {
    val zh: Boolean = Locale.getDefault().language == "zh"
    fun s(zhText: String, en: String) = if (zh) zhText else en
    fun f(zhFmt: String, enFmt: String, vararg args: Any?) = String.format(if (zh) zhFmt else enFmt, *args)
}
