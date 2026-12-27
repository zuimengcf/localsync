package io.localsync.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import io.localsync.discovery.Announcement
import io.localsync.discovery.DiscoveredDevice
import io.localsync.discovery.DiscoverySource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class NsdDiscovery(
    context: Context,
    private var deviceId: String = "",
    appLabel: String = "localsync",
    private val logger: (String, Throwable?) -> Unit = { _, _ -> }
) : DiscoverySource {
    private val serviceLabel: String = appLabel
    private val serviceType: String = "_$appLabel._tcp."
    private var self: Announcement? = null
    private var onFound: ((DiscoveredDevice) -> Unit)? = null
    // LocalSend compatibility belongs to the default localsync namespace only.
    private val extraTypes: Map<String, String> = if (serviceLabel == "localsync") mapOf("_localsend._tcp." to "localsend") else emptyMap()

    override fun start(self: Announcement, onFound: (DiscoveredDevice) -> Unit) {
        this.self = self
        this.deviceId = self.deviceId
        this.onFound = onFound
        register(self.alias, self.port)
        discoverAll()
    }

    override fun refresh() {
        stopDiscovery(); discoverAll()
    }

    data class Peer(val deviceId: String, val name: String, val host: String, val port: Int, val seenAt: Long) {
        val baseUrl get() = "http://$host:$port"
    }

    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val peers = ConcurrentHashMap<String, Peer>()
    private val resolveQueue = ConcurrentLinkedQueue<Pair<NsdServiceInfo, String>>() // info -> app
    private val resolving = AtomicBoolean(false)
    private var regListenerRef: NsdManager.RegistrationListener? = null
    private val discListeners = ConcurrentHashMap<String, NsdManager.DiscoveryListener>()
    private var multicastLock: WifiManager.MulticastLock? = null

    fun peers(): List<Peer> = peers.values.sortedByDescending { it.seenAt }

    @Synchronized
    fun register(name: String, port: Int) {
        unregister()
        val info = NsdServiceInfo().apply {
            serviceName = name.ifBlank { "localsync" }
            serviceType = this@NsdDiscovery.serviceType
            setPort(port)
            setAttribute("id", deviceId)
            self?.let { setAttribute("fp", it.fingerprint); setAttribute("pk", it.pub); if (it.avatar.isNotEmpty()) setAttribute("av", it.avatar) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = logger("nsd registered ${info.serviceName}", null)
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = logger("nsd register failed $code", null)
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onSuccess { regListenerRef = l }
            .onFailure { logger("nsd register error", it) }
    }

    @Synchronized
    fun unregister() {
        regListenerRef?.let { runCatching { nsd.unregisterService(it) } }
        regListenerRef = null
    }

    @Synchronized
    private fun discoverAll() {
        acquireMulticast()
        (listOf(serviceType) + extraTypes.keys).forEach { type -> discover(type) }
    }

    @Synchronized
    private fun discover(type: String) {
        if (discListeners.containsKey(type)) return
        val appLabel = if (type == serviceType) serviceLabel else extraTypes[type] ?: serviceLabel
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, code: Int) {
                logger("nsd discovery failed $serviceType code=$code", null)
                discListeners.remove(serviceType)
            }

            override fun onStopDiscoveryFailed(serviceType: String, code: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                resolveQueue.add(info to appLabel)
                resolveNext()
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                peers.values.removeAll { it.name == info.serviceName }
            }
        }
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l) }
            .onSuccess { discListeners[type] = l }
            .onFailure { logger("nsd discover error $type", it) }
    }

    @Synchronized
    fun stopDiscovery() {
        discListeners.forEach { (_, l) -> runCatching { nsd.stopServiceDiscovery(l) } }
        discListeners.clear()
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
    }

    override fun stop() {
        stopDiscovery()
        unregister()
    }

    private fun resolveNext() {
        if (!resolving.compareAndSet(false, true)) return
        val (info, appLabel) = resolveQueue.poll() ?: run { resolving.set(false); return }
        @Suppress("DEPRECATION")
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                resolving.set(false)
                resolveNext()
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                val id = info.attributes["id"]?.let { String(it, Charsets.UTF_8) }.orEmpty()
                val host = hostOf(info)
                val bareHost: String = host?.let { it.removePrefix("[").removeSuffix("]") } ?: ""
                val key = if (id.isNotEmpty()) id else bareHost + ":" + info.port
                if (key != deviceId && id != deviceId && host != null) {
                    val now = System.currentTimeMillis()
                    peers[key] = Peer(key, info.serviceName, host, info.port, now)
                    fun attr(k: String) = info.attributes[k]?.let { String(it, Charsets.UTF_8) }.orEmpty()
                    runCatching {
                        onFound?.invoke(DiscoveredDevice(key, info.serviceName, attr("fp"), attr("pk"),
                            bareHost, info.port, now, "mdns", attr("av"), appLabel))
                    }
                }
                resolving.set(false)
                resolveNext()
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun hostOf(info: NsdServiceInfo): String? {
        val addr = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull() else info.host
        return addr?.hostAddress?.substringBefore('%')?.let { if (':' in it) "[$it]" else it }
    }

    private fun acquireMulticast() {
        runCatching {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("localsync").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }
}
