package io.localsync.desktop

import java.io.File

class Cli(private val hub: DesktopHub) {
    fun run() {
        println("LocalSync $VERSION  ${hub.node.name}  id=${hub.node.deviceId}  fp=${hub.node.identity.fingerprint}  port=${hub.node.port}")
        println("data: ${hub.dataDir}   inbox: ${hub.inboxDir()}   type 'help' for commands")
        val input = System.`in`.bufferedReader()
        while (true) {
            print("> "); System.out.flush()
            val line = input.readLine() ?: run {
                while (true) Thread.sleep(60_000)
                @Suppress("UNREACHABLE_CODE") return
            }
            val parts = line.trim().split(Regex("\\s+"), limit = 3)
            try {
                when (parts[0]) {
                    "" -> {}
                    "help" -> println(
                        """
                        peers                     list devices (discovered + paired)
                        add <host:port>           add a device by address and start pairing
                        pair <id|host:port>       start pairing
                        pending                   list pairings waiting for confirmation
                        yes <id> [trust-new-key]  confirm a pairing after comparing the code on both screens
                        no <id>                   reject a pairing
                        unpair <id>
                        folders                   list sync folders
                        folder <id> <dir>         add a sync folder (same id on every device)
                        sync                      sync with all paired online devices now
                        send <id> <file|dir>      quick-send a file or folder
                        text <id> <message>       send text
                        offers / accept <n> / reject <n>
                        transfers                 quick-send transfer progress
                        status                    node summary (port, transfers, sleep, media)
                        chat                      recent text messages
                        log                       recent log
                        quit
                        """.trimIndent()
                    )
                    "peers" -> { hub.refreshPeers(); hub.peers.value.forEach { p ->
                        println("${p.deviceId.take(16)}  ${p.name}  #${p.fingerprint.take(8)}  ${if (p.paired) "paired" else "unpaired"}  ${p.baseUrl ?: "offline"}") } }
                    "add" -> hub.addByAddress(arg(parts, 1))
                    "pair" -> {
                        val a = arg(parts, 1)
                        val url = peer(a)?.baseUrl ?: DesktopHub.normalizeUrl(a) ?: error("unknown device")
                        hub.pair(url)
                    }
                    "pending" -> hub.pairings.value.forEach { println("${it.peerId.take(16)}  ${it.peerName}  code ${it.code}  #${it.fingerprint.take(8)}" +
                            (if (it.keyChanged) "  !! KEY CHANGED (was #${it.previousFingerprint?.take(8)})" else "")) }
                    "yes" -> {
                        val p = hub.pairings.value.firstOrNull { it.peerId.startsWith(arg(parts, 1)) } ?: error("no such pending pairing")
                        hub.confirmPairing(p, acceptKeyChange = parts.getOrNull(2) == "trust-new-key")
                    }
                    "no" -> hub.pairings.value.firstOrNull { it.peerId.startsWith(arg(parts, 1)) }?.let { hub.rejectPairing(it) }
                    "unpair" -> hub.unpair(peer(arg(parts, 1))?.deviceId ?: error("unknown device"))
                    "folders" -> hub.settings.folders.forEach { println("${it.id}  ${it.path}") }
                    "folder" -> println(hub.addFolder(arg(parts, 1), File(arg(parts, 2))) ?: "ok")
                    "sync" -> hub.syncAll()
                    "send" -> hub.sendFiles(peer(arg(parts, 1)) ?: error("unknown device"), listOf(File(arg(parts, 2))))
                    "text" -> hub.sendText(peer(arg(parts, 1)) ?: error("unknown device"), arg(parts, 2))
                    "offers" -> hub.offers.value.forEachIndexed { i, o ->
                        println("$i  ${o.offer.senderName}  ${o.offer.files.size} file(s)  ${Fmt.size(o.offer.files.sumOf { it.size })}  ${if (o.offer.paired) "paired" else "unpaired"}") }
                    "accept", "reject" -> hub.offers.value.getOrNull(arg(parts, 1).toInt())?.let { hub.answerOffer(it, parts[0] == "accept") }
                    "transfers" -> {
                        val l = hub.transfers.value
                        if (l.isEmpty()) println(T.s("（无快传记录）", "(no transfers)"))
                        l.take(20).forEach { t ->
                            val pct = if (t.total > 0) " %3d%%".format(t.done * 100 / t.total) else ""
                            println("${t.peerName}  ${t.label}  ${Fmt.size(t.done)}/${Fmt.size(t.total)}$pct  ${t.state}" +
                                    (t.error?.let { "  ($it)" } ?: ""))
                        }
                    }
                    "status" -> {
                        println("name=${hub.node.name}  port=${hub.node.port}  fp=${hub.node.identity.fingerprint.take(16)}")
                        println("peers=${hub.peers.value.size}  folders=${hub.settings.folders.size}  interval=${hub.settings.syncIntervalSec}s")
                        println("asleep=${hub.isAsleep()}  idleTimeout=${hub.settings.idleTimeoutMin}min  media=${hub.mediaUrl() ?: "off"}")
                        println("active transfers: ${hub.transfers.value.count { it.state == "sending" || it.state == "waiting" }}")
                    }
                    "chat" -> hub.chat.value.take(20).forEach { println((if (it.outgoing) "-> " else "<- ") + "${it.peerName}: ${it.text}") }
                    "log" -> hub.log.value.take(30).reversed().forEach(::println)
                    "quit", "exit" -> return
                    else -> println("unknown command, type 'help'")
                }
            } catch (e: Exception) {
                println("error: ${e.message}")
            }
        }
    }

    private fun arg(p: List<String>, i: Int) = p.getOrNull(i) ?: throw IllegalArgumentException("missing argument")

    private fun peer(prefix: String): PeerView? {
        hub.refreshPeers()
        return hub.peers.value.firstOrNull { it.deviceId.startsWith(prefix) } ?: hub.peers.value.firstOrNull { it.name == prefix }
    }
}

object Fmt {
    fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB")
        var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return if (v < 10) "%.1f %s".format(v, u[i]) else "%.0f %s".format(v, u[i])
    }
}
