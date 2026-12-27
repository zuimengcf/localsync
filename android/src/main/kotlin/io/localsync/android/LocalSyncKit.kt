package io.localsync.android

import android.content.Context
import io.localsync.LocalSyncNode
import io.localsync.TrustedPeer
import io.localsync.crypto.PendingPairing
import io.localsync.send.IncomingMessage
import io.localsync.send.IncomingOffer
import io.localsync.send.ReceivedFile
import io.localsync.discovery.DiscoveredDevice
import io.localsync.discovery.MulticastDiscovery
import io.localsync.files.FolderCollection
import io.localsync.net.KernelProfile
import io.localsync.net.PeerAddr
import io.localsync.net.SyncSession
import java.io.File

/**
 * One-stop entry point for embedding the LocalSync kernel in another Android app.
 *
 * Everything has a default, so a host app can start with one line:
 *
 * ```
 * val kit = LocalSyncKit(context)          // appId = package name, name = Build.MODEL
 * kit.syncFolder()                          // <filesDir>/localsync, id "localsync"
 * kit.onPairingRequest = { p -> showCode(p.code) }
 * kit.start()
 * kit.autoSync()                            // sync all trusted peers every 20 s
 * ```
 *
 * The kit wires the four pieces every host app otherwise has to assemble by hand:
 * [SqliteSyncStore] (own database), [KeystoreKeyProvider] (own alias), [LocalSyncNode]
 * (kernel, profile derived from [appId]) and both discovery sources (mDNS + multicast).
 *
 * Every appId gets an isolated namespace (route prefix, TCP ports, multicast port,
 * database name, keystore alias, meta directory, mDNS service type), so two different
 * apps using this kit cannot see or talk to each other, while the reserved id
 * `localsync` keeps the original behaviour (including LocalSend compatibility).
 */
class LocalSyncKit(
    context: Context,
    val appId: String = appIdFor(context),
    deviceName: String = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android",
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    val profile: KernelProfile =
        if (appId == KernelProfile.LOCALSYNC_ID) KernelProfile.LOCALSYNC else KernelProfile.forApp(appId)

    private val appCtx: Context = context.applicationContext
    private val store = SqliteSyncStore(appCtx, profile.dbName)
    private val keys = KeystoreKeyProvider(store, alias = profile.keyAlias, logger = logger)

    val node: LocalSyncNode = LocalSyncNode(
        store,
        deviceName,
        logger = logger,
        keyProvider = keys,
        profile = profile,
    )

    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    init {
        // Sensible defaults so the host does not have to configure receive paths or policies.
        node.tempDir = File(appCtx.cacheDir, "localsync-$appId").apply { mkdirs() }
        node.inbox = File(defaultInbox, "").apply { mkdirs() }
        // Files/text from a paired device are accepted automatically; unpaired offers still need
        // the host to answer through [onIncomingOffer].
        node.onIncomingOffer = { offer -> offer.paired }
    }

    /** Where received files are written: `<external files dir>/localsync`, falling back to app files. */
    val defaultInbox: File get() = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "localsync")

    /** Raised when a remote device asks to pair with us (show [PendingPairing.code] to the user). */
    var onPairingRequest: (PendingPairing) -> Unit
        get() = node.onPairingRequest
        set(v) { node.onPairingRequest = v }

    /** Raised whenever the list of visible peers changes. Set before [start]. */
    var onPeersChanged: ((List<DiscoveredDevice>) -> Unit)? = null

    /** Raised after each successful automatic sync. */
    var onSyncDone: ((peerId: String, report: SyncSession.Report) -> Unit)?
        get() = node.onSyncDone
        set(v) { node.onSyncDone = v }

    /** The default synced folder: `<app filesDir>/localsync`. */
    val defaultFolder: File get() = File(appCtx.filesDir, DEFAULT_FOLDER_ID)

    /**
     * Starts the kernel: HTTP server on a free port starting at [KernelProfile.basePort],
     * plus mDNS and multicast discovery. Returns false when every port in the retry window
     * is taken.
     */
    fun start(portRetries: Int = 4): Boolean {
        acquireMulticastLock()
        var last: Exception? = null
        for (i in 0 until portRetries) {
            try {
                node.start(
                    profile.basePort + i,
                    listOf(
                        NsdDiscovery(appCtx, appLabel = profile.serviceLabel, logger = logger),
                        MulticastDiscovery(port = profile.multicastPort, logger = logger),
                    ),
                )
                node.discovery?.addListener { list -> onPeersChanged?.invoke(list) }
                return true
            } catch (e: Exception) {
                last = e
                var cause: Throwable? = e
                while (cause?.cause != null && cause !is java.net.BindException) cause = cause.cause
                if (cause !is java.net.BindException) throw e
            }
        }
        releaseMulticastLock()
        logger("localsync($appId): no free port in ${profile.basePort}..${profile.basePort + portRetries - 1}", last)
        return false
    }

    /** Stops auto sync, the HTTP server and discovery. Safe to call twice. */
    fun stop() {
        runCatching { node.stop() }
        releaseMulticastLock()
    }

    /** Registers a synced folder with explicit id and path. The meta dir is injected by the kernel. */
    fun addFolder(id: String, root: File, ignore: List<String> = emptyList()): FolderCollection =
        node.syncFolder(root, id, ignore)

    /**
     * Registers the default synced folder. Devices using the same id exchange its content,
     * so two apps calling `syncFolder()` with no arguments sync their `localsync` folders.
     */
    fun syncFolder(
        dir: File = defaultFolder,
        id: String = DEFAULT_FOLDER_ID,
        ignore: List<String> = emptyList(),
    ): FolderCollection = node.syncFolder(dir, id, ignore)

    /** Devices currently visible in this app's namespace. */
    fun peers(): List<DiscoveredDevice> = node.discovery?.devices().orEmpty()

    /** Peers that already completed pairing. */
    fun trusted(): List<TrustedPeer> = node.trustedPeers()

    /** Incoming quick-send offer from a device that is not paired yet; return true to accept. */
    var onIncomingOffer: (IncomingOffer) -> Boolean
        get() = node.onIncomingOffer
        set(v) { node.onIncomingOffer = v }

    /** A file (or a text carried as a file) has been received and saved into [defaultInbox]. */
    var onFileReceived: (ReceivedFile) -> Unit
        get() = node.onFileReceivedFrom
        set(v) { node.onFileReceivedFrom = v }

    /** A text message arrived. */
    var onMessage: (IncomingMessage) -> Unit
        get() = node.onMessage
        set(v) { node.onMessage = v }

    /** Receives everything into a custom directory instead of [defaultInbox]. */
    fun inbox(dir: File) {
        if (!dir.exists()) dir.mkdirs()
        node.inbox = dir
    }

    /** Sends text to a paired peer (falls back to a file transfer for very long text). */
    fun sendText(peerId: String, text: String) = node.sendText(peerFor(peerId), text)

    /** Sends files to a paired peer; [relPaths] keeps relative paths for folder-shaped transfers. */
    fun sendFiles(
        peerId: String,
        files: List<File>,
        relPaths: List<String>? = null,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ) = node.sendFiles(peerFor(peerId), files, relPaths = relPaths, progress = progress)

    private fun peerFor(peerId: String): PeerAddr {
        val d = peers().firstOrNull { it.deviceId == peerId }
            ?: throw IllegalStateException("peer $peerId is not visible right now")
        return PeerAddr("http://${d.host}:${d.port}", d.deviceId)
    }

    /** Starts pairing with a discovered peer; returns the pending pairing with its 6-digit code. */
    fun pair(host: String, port: Int): PendingPairing = node.startPairing("http://$host:$port")

    fun pair(device: DiscoveredDevice): PendingPairing = pair(device.host, device.port)

    /** Must be called after the user confirmed the code matches on both screens. */
    fun confirmPairing(peerId: String, acceptKeyChange: Boolean = false): TrustedPeer =
        node.confirmPairing(peerId, acceptKeyChange)

    fun rejectPairing(peerId: String) = node.rejectPairing(peerId)

    fun unpair(peerId: String) = node.unpair(peerId)

    /** Syncs all registered folders with one paired peer, looked up by deviceId. */
    fun syncWith(peerId: String): SyncSession.Report? {
        val d = peers().firstOrNull { it.deviceId == peerId } ?: return null
        return node.syncWith(PeerAddr("http://${d.host}:${d.port}", d.deviceId))
    }

    /**
     * One pass over every trusted peer that is currently visible: rescan local folders, then
     * sync each of them. Returns how many peers were synced.
     */
    fun syncOnce(): Int = node.syncOnce()

    /**
     * Repeats [syncOnce] every [intervalMs]. No-op when already running. Pairing is still a
     * deliberate user action (the 6-digit code check); everything after that is automatic.
     */
    fun autoSync(intervalMs: Long = 20_000L) = node.startAutoSync(intervalMs)

    fun stopAutoSync() = node.stopAutoSync()

    /** Local address as `host:port`, for display only. */
    fun localEndpoint(): String = "${localIp()}:${node.port}"

    private fun localIp(): String = runCatching {
        val ifaces = java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        val lan = ifaces.filter { n ->
            n.name.startsWith("wlan") || n.name.startsWith("eth") || n.name.startsWith("ap")
        }
        (lan + ifaces).flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull() ?: "?"

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = appCtx.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            multicastLock = wifi.createMulticastLock("localsync-$appId").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null
    }

    companion object {
        /** Id of the folder used by [syncFolder] when the caller does not name one. */
        const val DEFAULT_FOLDER_ID = "localsync"

        private val APP_ID_RE = Regex("[a-z0-9][a-z0-9-]{0,31}")

        /**
         * Derives a valid appId from the host package name, e.g.
         * `com.example.myapp` -> `com-example-myapp`. Deterministic, so reinstall keeps
         * the same namespace.
         */
        fun appIdFor(context: Context): String {
            val raw = context.packageName.lowercase()
            val s = buildString {
                var dash = false
                for (ch in raw) {
                    if (ch in 'a'..'z' || ch in '0'..'9') {
                        append(ch); dash = false
                    } else if (!dash && isNotEmpty()) {
                        append('-'); dash = true
                    }
                }
            }.trim('-').take(32).trim('-')
            val fixed = s.ifEmpty { "app" }
            return if (APP_ID_RE.matches(fixed)) fixed else ("app-$fixed").take(32).trim('-')
        }
    }
}
