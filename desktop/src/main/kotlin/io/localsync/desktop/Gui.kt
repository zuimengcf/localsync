package io.localsync.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.localsync.crypto.PendingPairing
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import javax.swing.JFileChooser

private val Brand = Color(0xFF2D6CDF)
private val Ok = Color(0xFF2E7D32)
private val Bad = Color(0xFFC62828)

fun runGui(hub: DesktopHub) = application {
    val state = rememberWindowState(width = 1040.dp, height = 720.dp)
    Window(onCloseRequest = { hub.stop(); exitApplication() }, state = state, title = "LocalSync $VERSION") {
        val dark = isSystemInDarkTheme()
        MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF9EBEF5)) else lightColorScheme(primary = Brand)) {
            Surface(Modifier.fillMaxSize()) { App(hub) }
        }
    }
}

private enum class Tab(val zh: String, val en: String, val sym: String) {
    DEVICES("设备", "Devices", "▣"), SEND("发送", "Send", "➤"), RECEIVE("接收", "Receive", "⬇"),
    SYNC("同步", "Sync", "⟳"), SETTINGS("设置", "Settings", "⚙")
}

@Composable
private fun App(hub: DesktopHub) {
    var tab by remember { mutableStateOf(Tab.DEVICES) }
    val offers by hub.offers.collectAsState()
    val pairings by hub.pairings.collectAsState()
    Row(Modifier.fillMaxSize()) {
        NavigationRail {
            Spacer(Modifier.height(8.dp))
            Tab.entries.forEach { t ->
                NavigationRailItem(selected = tab == t, onClick = { tab = t },
                    icon = { Text(t.sym, fontSize = 20.sp) },
                    label = {
                        val badge = when (t) { Tab.RECEIVE -> offers.size; Tab.DEVICES -> pairings.size; else -> 0 }
                        Text(T.s(t.zh, t.en) + if (badge > 0) " ($badge)" else "")
                    })
            }
        }
        Box(Modifier.fillMaxSize().padding(16.dp)) {
            when (tab) {
                Tab.DEVICES -> DevicesTab(hub)
                Tab.SEND -> SendTab(hub)
                Tab.RECEIVE -> ReceiveTab(hub)
                Tab.SYNC -> SyncTab(hub)
                Tab.SETTINGS -> SettingsTab(hub)
            }
        }
    }
    pairings.firstOrNull()?.let { PairingDialog(hub, it) }
    if (pairings.isEmpty()) offers.firstOrNull()?.let { OfferDialog(hub, it) }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))

@Composable
private fun Muted(text: String) = Text(text, color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodySmall)


@Composable
private fun DevicesTab(hub: DesktopHub) {
    val peers by hub.peers.collectAsState()
    hub.tick.collectAsState().value
    var addr by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Title(T.s("设备", "Devices"))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(T.f("本机：%s", "This computer: %s", hub.node.name), fontWeight = FontWeight.SemiBold)
                SelectionContainer {
                    Text(T.f("地址 %s:%d · 指纹 %s", "Address %s:%d · fingerprint %s", localIp(), hub.node.port, hub.node.identity.fingerprint),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(addr, { addr = it }, singleLine = true, modifier = Modifier.width(320.dp),
                label = { Text(T.s("按地址添加（IP:端口）", "Add by address (IP:port)")) })
            Spacer(Modifier.width(8.dp))
            Button(onClick = { hub.addByAddress(addr); addr = "" }, enabled = addr.isNotBlank()) { Text(T.s("添加并配对", "Add & pair")) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { hub.node.discovery?.refresh(); hub.refreshPeers() }) { Text(T.s("重新搜索", "Rescan")) }
        }
        Spacer(Modifier.height(12.dp))
        if (peers.isEmpty()) Muted(T.s("还没有发现设备。确认手机和电脑在同一 Wi-Fi，或按地址添加（手机接收页可看到地址）。",
            "No devices yet. Make sure both are on the same Wi-Fi, or add by address (shown on the phone's Receive tab)."))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(peers, key = { it.deviceId }) { p ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("●", color = if (p.baseUrl != null && p.online != null) Ok else MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(hub.label(p.name), fontWeight = FontWeight.SemiBold)
                            Muted("#${p.fingerprint.take(8)} · " + (if (p.paired) T.s("已配对", "Paired") else T.s("未配对", "Not paired")) +
                                    " · " + (p.baseUrl ?: T.s("离线", "offline")))
                        }
                        if (!p.paired && p.baseUrl != null) Button(onClick = { hub.pair(p.baseUrl!!) }) { Text(T.s("配对", "Pair")) }
                        if (p.paired) {
                            OutlinedButton(onClick = { hub.syncAll() }, enabled = p.baseUrl != null) { Text(T.s("同步", "Sync")) }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { hub.unpair(p.deviceId) }) { Text(T.s("解除配对", "Unpair"), color = Bad) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairingDialog(hub: DesktopHub, p: PendingPairing) {
    var trustNew by remember(p.peerId, p.fingerprint) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(T.f("与 %s 配对", "Pair with %s", hub.label(p.peerName))) },
        text = {
            Column {
                if (p.keyChanged) {
                    Text(T.s("⚠ 这台设备的身份密钥变了", "⚠ This device's identity key changed"), color = Bad, fontWeight = FontWeight.Bold)
                    Text("#${p.previousFingerprint.orEmpty().take(8)} → #${p.fingerprint.take(8)}", fontFamily = FontFamily.Monospace)
                    Muted(T.s("可能是对方重装了应用或换了手机，也可能有人冒充。不确定就取消。",
                        "The other device may have been reinstalled — or someone may be impersonating it. Cancel if unsure."))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(trustNew, { trustNew = it }); Text(T.s("我确认，信任新身份", "I confirm, trust the new identity"))
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                }
                Text(T.s("确认两台设备显示的配对码一致：", "Check that both devices show the same code:"))
                Spacer(Modifier.height(8.dp))
                Text(p.code.chunked(3).joinToString(" "), fontFamily = FontFamily.Monospace, fontSize = 34.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Muted(T.f("对方指纹 %s", "Peer fingerprint %s", p.fingerprint))
            }
        },
        confirmButton = {
            Button(onClick = { hub.confirmPairing(p, acceptKeyChange = p.keyChanged && trustNew) }, enabled = !p.keyChanged || trustNew) {
                Text(T.s("一致，配对", "Codes match, pair"))
            }
        },
        dismissButton = { TextButton(onClick = { hub.rejectPairing(p) }) { Text(T.s("取消", "Cancel")) } }
    )
}


@Composable
private fun SendTab(hub: DesktopHub) {
    val peers by hub.peers.collectAsState()
    val transfers by hub.transfers.collectAsState()
    val chat by hub.chat.collectAsState()
    val online = peers.filter { it.baseUrl != null }
    var selected by remember { mutableStateOf<String?>(null) }
    val target = online.firstOrNull { it.deviceId == selected } ?: online.firstOrNull()
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Title(T.s("发送", "Send"))
            Text(T.s("发给：", "To:"))
            if (online.isEmpty()) Muted(T.s("没有在线设备", "No device online"))
            online.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected = target?.deviceId == p.deviceId, onClick = { selected = p.deviceId })
                    Text(hub.label(p.name) + if (p.paired) "" else T.s("（未配对，对方需确认）", " (not paired, needs approval)"))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row {
                Button(onClick = { pickFiles()?.let { f -> target?.let { hub.sendFiles(it, f) } } }, enabled = target != null) { Text(T.s("选择文件…", "Choose files…")) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { pickDir(T.s("选择要发送的文件夹", "Folder to send"))?.let { d -> target?.let { hub.sendFiles(it, listOf(d)) } } },
                    enabled = target != null) { Text(T.s("发送文件夹…", "Send folder…")) }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().height(120.dp), label = { Text(T.s("文字 / 链接", "Text / link")) })
            Row {
                Button(onClick = { target?.let { hub.sendText(it, text) }; text = "" }, enabled = target != null && text.isNotBlank()) { Text(T.s("发送文字", "Send text")) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { text = clipboardText() ?: text }) { Text(T.s("粘贴", "Paste")) }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(T.s("传输", "Transfers"), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { hub.clearTransfers() }) { Text(T.s("清除已完成", "Clear finished")) }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(transfers, key = { it.id }) { t ->
                    Column {
                        Text("${t.label} → ${hub.label(t.peerName)}  ·  " + when (t.state) {
                            "waiting" -> T.s("排队中", "queued"); "sending" -> T.s("发送中", "sending")
                            "done" -> T.s("已完成", "done"); "rejected" -> T.s("对方拒绝", "declined")
                            else -> T.s("失败", "failed") + (t.error?.let { ": $it" } ?: "")
                        }, color = when (t.state) { "done" -> Ok; "failed", "rejected" -> Bad; else -> Color.Unspecified })
                        if (t.state == "sending" || t.state == "waiting") {
                            LinearProgressIndicator(progress = { if (t.total > 0) (t.done.toFloat() / t.total).coerceIn(0f, 1f) else 0f },
                                modifier = Modifier.fillMaxWidth())
                            Muted("${Fmt.size(t.done)} / ${Fmt.size(t.total)}")
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.width(320.dp).fillMaxHeight()) {
            Title(T.s("消息", "Messages"))
            ChatList(chat)
        }
    }
}

@Composable
private fun ChatList(chat: List<ChatLine>) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(chat, key = { (if (it.outgoing) "o" else "i") + it.id }) { m ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Muted((if (m.outgoing) "→ " else "← ") + m.peerName + "  " + java.text.SimpleDateFormat("MM-dd HH:mm").format(java.util.Date(m.ts)) +
                            when (m.state) { "failed" -> T.s(" · 失败", " · failed"); "sending" -> " …"; "rejected" -> T.s(" · 被拒", " · declined"); else -> "" })
                    SelectionContainer { Text(m.text) }
                    TextButton(onClick = { copy(m.text) }) { Text(T.s("复制", "Copy")) }
                }
            }
        }
    }
}


@Composable
private fun ReceiveTab(hub: DesktopHub) {
    val received by hub.received.collectAsState()
    val chat by hub.chat.collectAsState()
    hub.tick.collectAsState().value
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f)) {
            Title(T.s("接收", "Receive"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(T.f("接收目录：%s", "Inbox: %s", hub.inboxDir().absolutePath), modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { open(hub.inboxDir()) }) { Text(T.s("打开", "Open")) }
            }
            Muted(T.f("在手机上选择「%s」即可发送到这台电脑；未配对设备发来的文件会先弹窗确认。",
                "Pick \"%s\" on the phone to send here; transfers from unpaired devices ask for approval first.", hub.node.name))
            Spacer(Modifier.height(12.dp))
            if (received.isEmpty()) Muted(T.s("本次运行还没有收到文件", "Nothing received since start"))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(received) { rf ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(rf.relPath.ifEmpty { rf.file.name })
                            Muted(hub.label(rf.senderName) + " · " + Fmt.size(rf.file.length()))
                        }
                        TextButton(onClick = { open(rf.file) }) { Text(T.s("打开", "Open")) }
                        TextButton(onClick = { open(rf.file.parentFile) }) { Text(T.s("所在目录", "Folder")) }
                    }
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.width(320.dp)) {
            Title(T.s("收到的文字", "Received text"))
            ChatList(chat.filter { !it.outgoing })
        }
    }
}

@Composable
private fun OfferDialog(hub: DesktopHub, r: DesktopHub.OfferRequest) {
    val o = r.offer
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (o.isText) T.f("%s 发来一段文字", "%s sent text", hub.label(o.senderName)) else T.f("%s 想发送 %d 个文件", "%s wants to send %d file(s)", hub.label(o.senderName), o.files.size)) },
        text = {
            Column {
                Text((if (o.paired) T.s("已配对设备", "Paired device") else T.s("未配对设备", "Unpaired device")) + " · #" + o.fingerprint.take(8),
                    color = if (o.paired) Ok else Bad)
                Spacer(Modifier.height(8.dp))
                o.files.take(8).forEach { Text("• ${it.relPath.ifEmpty { it.name }}  (${Fmt.size(it.size)})") }
                if (o.files.size > 8) Muted(T.f("还有 %d 个", "and %d more", o.files.size - 8))
                Spacer(Modifier.height(8.dp))
                Text(T.f("合计 %s，保存到 %s", "Total %s, saved to %s", Fmt.size(o.files.sumOf { it.size }), hub.inboxDir().absolutePath))
                Muted(T.s("60 秒内未回应将自动拒绝", "Declined automatically after 60 s"))
            }
        },
        confirmButton = { Button(onClick = { hub.answerOffer(r, true) }) { Text(T.s("接收", "Accept")) } },
        dismissButton = { TextButton(onClick = { hub.answerOffer(r, false) }) { Text(T.s("拒绝", "Decline")) } }
    )
}


@Composable
private fun SyncTab(hub: DesktopHub) {
    hub.tick.collectAsState().value
    val log by hub.log.collectAsState()
    var id by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Title(T.s("同步文件夹", "Sync folders"))
            Spacer(Modifier.weight(1f))
            Button(onClick = { hub.syncAll() }) { Text(T.s("立即同步", "Sync now")) }
        }
        Muted(T.f("每 %d 秒与已配对的在线设备同步一次。两端用相同的文件夹 ID 即可互相同步。",
            "Syncs with paired online devices every %d s. Use the same folder ID on both devices.", hub.settings.syncIntervalSec))
        Spacer(Modifier.height(8.dp))
        hub.settings.folders.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.id, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(160.dp))
                Text(f.path, modifier = Modifier.weight(1f))
                TextButton(onClick = { open(File(f.path)) }) { Text(T.s("打开", "Open")) }
                TextButton(onClick = { hub.removeFolder(f.id) }) { Text(T.s("移除", "Remove"), color = Bad) }
            }
        }
        if (hub.settings.folders.isEmpty()) Muted(T.s("还没有同步文件夹", "No sync folders yet"))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(id, { id = it; err = null }, singleLine = true, modifier = Modifier.width(240.dp),
                label = { Text(T.s("文件夹 ID（如 photos）", "Folder ID (e.g. photos)")) })
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                pickDir(T.s("选择要同步的文件夹", "Folder to sync"))?.let { d ->
                    err = hub.addFolder(id.ifBlank { d.name }, d); if (err == null) id = ""
                }
            }) { Text(T.s("选择目录并添加…", "Choose directory & add…")) }
        }
        err?.let { Text(it, color = Bad) }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text(T.s("记录", "Log"), fontWeight = FontWeight.SemiBold)
        LazyColumn { items(log) { SelectionContainer { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } } }
    }
}


@Composable
private fun SettingsTab(hub: DesktopHub) {
    hub.tick.collectAsState().value
    var name by remember { mutableStateOf(hub.node.name) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Title(T.s("设置", "Settings"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(T.s("设备名称（对方能看到）", "Device name (visible to others)")) })
            Spacer(Modifier.width(8.dp))
            Button(onClick = { hub.rename(name) }, enabled = name.isNotBlank() && name != hub.node.name) { Text(T.s("保存", "Save")) }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(T.f("接收目录：%s", "Inbox: %s", hub.inboxDir().absolutePath), modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { pickDir(T.s("选择接收目录", "Choose inbox"))?.let { hub.setInbox(it) } }) { Text(T.s("更改…", "Change…")) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(hub.settings.autoAcceptPaired, { hub.setAutoAccept(it) })
            Text(T.s("已配对设备发来的文件自动接收", "Auto-accept files from paired devices"))
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text(T.s("身份", "Identity"), fontWeight = FontWeight.SemiBold)
        SelectionContainer {
            Column {
                Text(T.f("设备 ID：%s", "Device ID: %s", hub.node.deviceId), fontFamily = FontFamily.Monospace)
                Text(T.f("指纹：%s", "Fingerprint: %s", hub.node.identity.fingerprint), fontFamily = FontFamily.Monospace)
            }
        }
        Row {
            TextButton(onClick = { copy(T.f("LocalSync 设备「%s」\n设备 ID：%s\n身份指纹：%s", "LocalSync device \"%s\"\nDevice ID: %s\nIdentity fingerprint: %s",
                hub.node.name, hub.node.deviceId, hub.node.identity.fingerprint)) }) { Text(T.s("复制指纹（导出核对）", "Copy fingerprint")) }
        }
        Muted(T.f("身份私钥保存在 %s（仅当前用户可读写，权限 600）。删除该文件会生成新身份，所有设备需要重新配对。",
            "The identity key is stored in %s (owner read/write only, mode 600). Deleting it creates a new identity; all devices must pair again.",
            hub.keys.file.absolutePath))
        Muted(T.f("数据目录：%s", "Data directory: %s", hub.dataDir.absolutePath))
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        AdvancedSection(hub)
        LocalSendSection(hub)
        IdleSection(hub)
        MediaSection(hub)
        Muted("LocalSync desktop $VERSION · Java ${System.getProperty("java.version")} · ${System.getProperty("os.name")}")
    }
}

@Composable
private fun SectionTitle(text: String) = Text(text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@Composable
private fun AdvancedSection(hub: DesktopHub) {
    val s = hub.settings
    val tick by hub.tick.collectAsState()
    var adaptive by remember(tick) { mutableStateOf(s.windowAdaptive) }
    var win by remember(tick) { mutableStateOf(s.window.toString()) }
    var comp by remember(tick) { mutableStateOf(s.compression) }
    var conn by remember(tick) { mutableStateOf(s.maxConnections.toString()) }
    var rate by remember(tick) { mutableStateOf(if (s.rateMbps > 0) s.rateMbps.toString() else "") }
    SectionTitle(T.s("传输参数", "Transfer settings"))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { adaptive = !adaptive }) {
        Checkbox(adaptive, { adaptive = it })
        Text(T.s("自适应传输窗口", "Adaptive transfer window"))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(win, { win = it }, singleLine = true, modifier = Modifier.width(140.dp),
            label = { Text(T.s("窗口大小 1-16", "Window size 1-16")) })
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(conn, { conn = it }, singleLine = true, modifier = Modifier.width(140.dp),
            label = { Text(T.s("最大连接数", "Max connections")) })
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(rate, { rate = it }, singleLine = true, modifier = Modifier.width(140.dp),
            label = { Text(T.s("限速 MB/s（空=不限）", "Rate limit MB/s (blank = off)")) })
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { comp = !comp }) {
        Checkbox(comp, { comp = it })
        Text(T.s("传输压缩", "Transfer compression"))
    }
    Button(onClick = {
        val w = win.toIntOrNull() ?: 4
        val c = conn.toIntOrNull() ?: 32
        val r = rate.toIntOrNull() ?: 0
        hub.setAdvanced(adaptive, w, comp, c, r)
    }, enabled = win.toIntOrNull() != null && conn.toIntOrNull() != null) { Text(T.s("应用传输参数", "Apply transfer settings")) }
}

@Composable
private fun LocalSendSection(hub: DesktopHub) {
    val s = hub.settings
    val tick by hub.tick.collectAsState()
    var compat by remember(tick) { mutableStateOf(s.localSendCompat) }
    var auto by remember(tick) { mutableStateOf(s.localSendAutoAccept) }
    var type by remember(tick) { mutableStateOf(s.deviceType) }
    SectionTitle(T.s("LocalSend 兼容", "LocalSend compatibility"))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { compat = !compat }) {
        Checkbox(compat, { compat = it })
        Text(T.s("启用 LocalSend v2 协议兼容（默认开启）", "Enable LocalSend v2 protocol compatibility (default on)"))
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { auto = !auto }) {
        Checkbox(auto, { auto = it })
        Text(T.s("自动接收 LocalSend 快传", "Auto-accept LocalSend transfers"))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(T.s("对外设备类型：", "Device type announced: "))
        listOf("desktop", "mobile", "headless", "server", "web").forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { type = t }.padding(horizontal = 4.dp)) {
                RadioButton(selected = type == t, onClick = { type = t })
                Text(t)
            }
        }
    }
    Button(onClick = { hub.setLocalSend(compat, auto, type) }) { Text(T.s("应用 LocalSend 设置", "Apply LocalSend settings")) }
}

@Composable
private fun IdleSection(hub: DesktopHub) {
    val s = hub.settings
    val tick by hub.tick.collectAsState()
    var idle by remember(tick) { mutableStateOf(if (s.idleTimeoutMin > 0) s.idleTimeoutMin.toString() else "") }
    SectionTitle(T.s("空闲休眠", "Idle sleep"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(idle, { idle = it }, singleLine = true, modifier = Modifier.width(140.dp),
            label = { Text(T.s("空闲分钟数（空=不休眠）", "Idle minutes (blank = off)")) })
        Spacer(Modifier.width(8.dp))
        Button(onClick = { hub.setIdleTimeoutMin(idle.toIntOrNull() ?: 0) }, enabled = idle.isEmpty() || idle.toIntOrNull() != null) {
            Text(T.s("应用", "Apply"))
        }
        if (hub.isAsleep()) {
            Spacer(Modifier.width(8.dp))
            Muted(T.s("已休眠，收到数据自动唤醒", "Asleep; wakes on activity"))
        }
    }
    Muted(T.s("空闲超过设定时间后暂停局域网发现以省电，收到任何数据自动唤醒。",
        "After the idle timeout, LAN discovery pauses to save resources and wakes on any incoming activity."))
}

@Composable
private fun MediaSection(hub: DesktopHub) {
    val s = hub.settings
    val tick by hub.tick.collectAsState()
    var enabled by remember(tick) { mutableStateOf(s.mediaEnabled) }
    var port by remember(tick) { mutableStateOf(if (s.mediaPort > 0) s.mediaPort.toString() else "") }
    var token by remember(tick) { mutableStateOf(s.mediaToken) }
    SectionTitle(T.s("媒体服务", "Media server"))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { enabled = !enabled }) {
        Checkbox(enabled, { enabled = it })
        Text(T.s("启用媒体服务（把同步文件夹分享为可浏览的网页）", "Enable media server (browse sync folders as a web page)"))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(port, { port = it }, singleLine = true, modifier = Modifier.width(140.dp),
            label = { Text(T.s("端口（空=随机）", "Port (blank = random)")) })
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(token, { token = it }, singleLine = true, modifier = Modifier.weight(1f),
            label = { Text(T.s("访问令牌（空=用指纹）", "Access token (blank = fingerprint)")) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { hub.setMedia(enabled, port.toIntOrNull() ?: 0, token) }) { Text(T.s("应用媒体设置", "Apply media settings")) }
        hub.mediaUrl()?.let { u ->
            Spacer(Modifier.width(8.dp))
            SelectionContainer { Text(u, fontFamily = FontFamily.Monospace, color = Ok) }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { copy(u) }) { Text(T.s("复制网址", "Copy URL")) }
        }
    }
    Muted(T.s("与 Android 端相同：手机浏览器可直接访问，令牌同时写入局域网公告供配对设备使用。",
        "Same as on Android: open the URL in a browser; the token is also announced over LAN for paired devices."))
}



private fun pickFiles(): List<File>? {
    val d = FileDialog(null as Frame?, T.s("选择要发送的文件", "Files to send"), FileDialog.LOAD)
    d.isMultipleMode = true
    d.isVisible = true
    return d.files?.toList()?.takeIf { it.isNotEmpty() }
}

private fun pickDir(title: String): File? {
    val c = JFileChooser().apply { dialogTitle = title; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
    return if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

private fun open(f: File?) {
    if (f == null) return
    runCatching { Desktop.getDesktop().open(f) }
}

private fun copy(s: String) {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(s), null) }
}

private fun clipboardText(): String? = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
}.getOrNull()

private fun localIp(): String = runCatching {
    java.net.DatagramSocket().use { s -> s.connect(java.net.InetAddress.getByName("10.255.255.255"), 1); s.localAddress.hostAddress }
}.getOrNull()?.takeIf { it != "0.0.0.0" } ?: runCatching { java.net.InetAddress.getLocalHost().hostAddress }.getOrDefault("?")

