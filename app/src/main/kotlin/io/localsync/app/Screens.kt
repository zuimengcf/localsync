package io.localsync.app

import android.widget.Toast
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.BitmapFactory
import io.localsync.crypto.PendingPairing
import io.localsync.discovery.DiscoveredDevice
import java.io.File

private enum class Tab(val label: Int, val icon: ImageVector) {
    RECEIVE(R.string.tab_receive, LsIcons.Inbox),
    SEND(R.string.tab_send, LsIcons.Send),
    MEDIA(R.string.tab_media, LsIcons.Media),
    SYNC(R.string.tab_sync, LsIcons.Sync),
    SETTINGS(R.string.tab_settings, LsIcons.Settings),
}

@Composable
fun LazyItemScope.itemMotion(): Modifier {
    val reduced = LocalReducedMotion.current
    return if (reduced) Modifier.animateItem(null, null, null)
    else Modifier.animateItem(tween(Motion.LIST, easing = Motion.Enter), tween(Motion.LIST, easing = Motion.Enter),
        tween(Motion.LIST, easing = Motion.Exit))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(act: MainActivity) {
    val hub = LocalSyncApp.hub
    val offers by hub.offers.collectAsState()
    val pairings by hub.pairings.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(if (UiState.selection.isNotEmpty()) 1 else 0) }
    val ctx = LocalContext.current
    val reduced = LocalReducedMotion.current

    LaunchedEffect(UiState.selection.size) { if (UiState.selection.isNotEmpty()) tab = Tab.SEND.ordinal }
    LaunchedEffect(UiState.openSend.value) { if (UiState.openSend.value > 0) tab = Tab.SEND.ordinal }
    LaunchedEffect(UiState.openTab.value) {
        when (UiState.openTab.value) { "receive" -> tab = Tab.RECEIVE.ordinal; "send" -> tab = Tab.SEND.ordinal; "sync" -> tab = Tab.SYNC.ordinal; "media" -> tab = Tab.MEDIA.ordinal }
        UiState.openTab.value = null
    }
    val unread by hub.unread.collectAsState()
    LaunchedEffect(UiState.toast.value) {
        UiState.toast.value?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show(); UiState.toast.value = null }
    }

    var topMenu by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Tab.entries[tab].label)) },
                actions = {
                    if (tab == Tab.RECEIVE.ordinal) {
                        Box {
                            IconButton(onClick = { topMenu = true }) {
                                Icon(LsIcons.More, stringResource(R.string.action_more))
                            }
                            DropdownMenu(expanded = topMenu, onDismissRequest = { topMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.stop_and_exit_short), color = MaterialTheme.colorScheme.error) },
                                    onClick = { topMenu = false; act.stopService() })
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = {
                            if (t == Tab.RECEIVE && unread > 0) BadgedBox(badge = {
                                Badge { Text(if (unread > 99) stringResource(R.string.badge_99_plus) else stringResource(R.string.count_plain, unread)) }
                            }) { Icon(t.icon, null) }
                            else Icon(t.icon, null)
                        }, label = { Text(stringResource(t.label)) })
                }
            }
        }
    ) { pad ->
        AnimatedContent(tab, Modifier.padding(pad).fillMaxSize(), label = "tab", transitionSpec = {
            if (reduced) EnterTransition.None togetherWith ExitTransition.None
            else fadeIn(tween(Motion.PAGE, easing = Motion.Enter)) togetherWith fadeOut(tween(Motion.PAGE / 2, easing = Motion.Exit))
        }) { t ->
            when (Tab.entries[t]) {
                Tab.RECEIVE -> ReceivePage(act, hub)
                Tab.SEND -> SendPage(act, hub)
                Tab.MEDIA -> MediaPage(act, hub)
                Tab.SYNC -> SyncPage(act, hub) { tab = Tab.SYNC.ordinal }
                Tab.SETTINGS -> SettingsPage(act, hub) { tab = Tab.SYNC.ordinal }
            }
        }
    }

    M3State.broadcastGroup.value?.let { g -> BroadcastResultDialog(hub, g) { M3State.broadcastGroup.value = null } }
    offers.firstOrNull()?.let { req -> IncomingDialog(hub, req) }
    if (offers.isEmpty()) pairings.firstOrNull()?.let { p -> PairingDialog(hub, p) }
    UiState.scanned.value?.let { link -> ScannedDialog(hub, link) { UiState.scanned.value = null } }
    UiState.successDialog.value?.let { info ->
        AlertDialog(
            onDismissRequest = { UiState.successDialog.value = null },
            icon = { Icon(LsIcons.Check, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(stringResource(R.string.dialog_success_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(info.msg)
                    if (info.text.isNotBlank()) SelectionContainer { Text(info.text) }
                }
            },
            confirmButton = { TextButton(onClick = { UiState.successDialog.value = null }) { Text(stringResource(R.string.action_ok)) } },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (info.files.size == 1) TextButton(enabled = info.files[0].isFile, onClick = {
                        act.openFile(info.files[0]); UiState.successDialog.value = null
                    }) { Text(stringResource(R.string.action_open)) }
                    if (info.files.isNotEmpty()) TextButton(onClick = {
                        act.forward(info.files); UiState.successDialog.value = null
                    }) { Text(stringResource(R.string.action_forward)) }
                    if (info.files.isNotEmpty()) TextButton(onClick = {
                        act.shareFiles(info.files); UiState.successDialog.value = null
                    }) { Text(stringResource(R.string.action_share)) }
                    if (info.text.isNotBlank()) {
                        TextButton(onClick = {
                            UiState.text.value = info.text; UiState.openSend.value++; UiState.successDialog.value = null
                        }) { Text(stringResource(R.string.action_edit)) }
                        TextButton(onClick = {
                            act.copyText(info.text); UiState.successDialog.value = null
                        }) { Text(stringResource(R.string.action_copy)) }
                    }
                }
            }
        )
    }
    UiState.pasteChoice.value?.let { (img, txt) ->
        AlertDialog(onDismissRequest = { UiState.pasteChoice.value = null }, title = { Text(stringResource(R.string.paste_both_title)) },
            text = { Text(txt, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmButton = { TextButton(onClick = { act.pasteImage(img); act.pasteText(txt); UiState.pasteChoice.value = null }) { Text(stringResource(R.string.paste_both)) } },
            dismissButton = {
                Row {
                    TextButton(onClick = { act.pasteImage(img); UiState.pasteChoice.value = null }) { Text(stringResource(R.string.paste_image)) }
                    TextButton(onClick = { act.pasteText(txt); UiState.pasteChoice.value = null }) { Text(stringResource(R.string.paste_text)) }
                }
            })
    }
}

@Composable
private fun ScannedDialog(hub: Hub, link: Qr.Link, close: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(R.string.scan_add_title, link.name.ifEmpty { link.host })) },
        text = {
            Column {
                Text(stringResource(R.string.host_port, link.host, link.port))
                Text(stringResource(R.string.fingerprint_short, link.fp), fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.outline)
                if (busy) Text(stringResource(R.string.connecting), color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                hub.probe(link.baseUrl, link.deviceId.ifEmpty { null }, link.fp.ifEmpty { null }) { d ->
                    if (d == null) UiState.toast.value = S(R.string.toast_probe_failed_identity)
                    else if (!hub.isPaired(d.deviceId)) hub.pair(d.baseUrl)
                    else UiState.toast.value = S(R.string.log_device_added, d.alias)
                    close()
                }
            }) { Text(stringResource(R.string.action_add_and_pair)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReceivePage(act: MainActivity, hub: Hub) {
    val tick by hub.tick.collectAsState()
    LaunchedEffect(tick) { }
    val values by LocalSyncApp.settings.values.collectAsState()
    val cardStyle = cardStyleOf(values[SettingsRegistry.cardStyle.key] ?: SettingsRegistry.cardStyle.default)
    val receivingLive by hub.receiving.collectAsState()
    val info = hub.node.info()
    val received by hub.received.collectAsState()
    val loaded by hub.receivedLoaded.collectAsState()
    val chat by hub.chat.collectAsState()
    var qrBig by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<ReceivedRow?>(null) }
    var preview by remember { mutableStateOf<Pair<List<File>, Int>?>(null) }
    var deleteFor by remember { mutableStateOf<ReceivedRow?>(null) }
    var showAllReceived by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(received.size) { if (received.any { !it.read }) hub.markReceivedRead() }
    val qrText = remember(info.fingerprint, hub.localAddress()) { Qr.link(hub.localAddress(), info.deviceId, info.fingerprint, hub.node.name) }
    val incoming = chat.filter { it.incoming }.take(30)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Spacer(Modifier.height(12.dp))
            val ctx = LocalContext.current
            val myEmoji = AvatarStore.tokenForDisplay(ctx)
            val myImg = AvatarStore.selfImage(ctx)
            Box(
                Modifier.size(140.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).appear(),
                contentAlignment = Alignment.Center
            ) {
                if (myImg != null) {
                    val bmp = remember(myImg) { runCatching { BitmapFactory.decodeFile(myImg.absolutePath)?.asImageBitmap() }.getOrNull() }
                    if (bmp != null) androidx.compose.foundation.Image(bmp, null, Modifier.size(140.dp).clip(CircleShape))
                    else Text(myEmoji, fontSize = 64.sp)
                } else Text(myEmoji, fontSize = 64.sp)
            }
            Spacer(Modifier.height(20.dp))
            Text(hub.node.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.fingerprint_short, info.fingerprint.take(8)), color = MaterialTheme.colorScheme.outline, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(4.dp))
            Text(if (hub.node.port > 0) hub.localAddress() else stringResource(R.string.address_offline),
                color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(16.dp))
            val up = hub.node.port > 0
            val starting = UiState.startingService.value
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(when {
                        up -> Status.SUCCESS
                        starting -> Status.PROGRESS
                        else -> Status.OFFLINE
                    }, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(when {
                            up && hub.isAsleep() -> R.string.state_sleeping
                            up -> R.string.state_discoverable
                            starting -> R.string.state_starting
                            else -> R.string.state_paused
                        }), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        if (up) Text(hub.localAddress(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Switch(
                        checked = up,
                        enabled = !starting,
                        onCheckedChange = { on ->
                            if (on) SyncService.start(act)
                            else act.startService(Intent(act, SyncService::class.java).setAction(SyncService.ACTION_PAUSE))
                        }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.saved_to, hub.inboxDir().absolutePath), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp))
            Spacer(Modifier.height(12.dp))
            if (receivingLive.isNotEmpty()) {
                receivingLive.values.forEach { rn ->
                    LiveTransferCard(title = stringResource(R.string.live_receiving_title, rn.sender),
                        files = rn.files, done = rn.done, bytes = rn.bytes, totalBytes = rn.totalBytes,
                        speedBps = rn.speedBps, cardStyle = cardStyle)
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (up && !hub.localAddress().startsWith("?")) {
                QrImage(qrText, Modifier.size(130.dp).clickable { qrBig = true })
                Text(stringResource(R.string.qr_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.height(16.dp))
        }
        if (!loaded) item { SkeletonList(3, Modifier.padding(top = 8.dp)) }
        if (incoming.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.sec_recent_messages), Modifier.fillMaxWidth()) }
            items(incoming, key = { "m" + it.id }) { m -> Box(itemMotion().appear()) { MessageCard(act, hub, m, cardStyle) } }
        }
        if (received.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.sec_received_files), Modifier.fillMaxWidth()) }
            val groupsAll = received.groupBy { it.batch.ifEmpty { it.id.toString() } }.toList()
            val groups = if (showAllReceived) groupsAll else groupsAll.take(4)
            for ((key, rows) in groups) {
                item(key = "g$key") {
                    val files = rows.map { File(it.path) }
                    StyleCard(cardStyle, itemMotion().appear().fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (rows.any { !it.read }) { StatusBadge(Status.UNREAD); Spacer(Modifier.width(6.dp)) }
                                Text(rows[0].fromName, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(pluralStringResource(R.plurals.batch_summary, rows.size, rows.size, human(rows.sumOf { it.size }), clock(rows[0].createdAt)),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                            }
                            Spacer(Modifier.height(8.dp))
                            val media = rows.filter { Thumbs.isImage(File(it.path)) || Thumbs.isVideo(File(it.path)) }
                            if (media.isNotEmpty()) {
                                media.chunked(4).forEach { line ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                                        line.forEach { r ->
                                            val f = File(r.path)
                                            Box {
                                                Thumb(f, Modifier.size(72.dp).clip(RoundedCornerShape(6.dp)).combinedClickable(
                                                    onClick = { if (f.isFile) preview = media.map { File(it.path) } to media.indexOf(r) else UiState.toast.value = S(R.string.toast_file_gone) },
                                                    onLongClick = { menuFor = r }))
                                                FileBadge(r, f, Modifier.align(Alignment.TopEnd).padding(3.dp))
                                            }
                                        }
                                    }
                                }
                            }
                            rows.filter { it !in media }.forEach { r ->
                                val f = File(r.path)
                                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { act.openFile(f) }, onLongClick = { menuFor = r })
                                    .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box {
                                        Thumb(f, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)), 96)
                                        FileBadge(r, f, Modifier.align(Alignment.TopEnd), 12.dp)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            color = if (f.isFile) Color.Unspecified else MaterialTheme.colorScheme.outline)
                                        Text(if (f.isFile) human(r.size) else stringResource(R.string.size_moved, human(r.size)),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                    }
                                    IconButton(onClick = { act.openFile(f) }, enabled = f.isFile) {
                                        Icon(LsIcons.Open, stringResource(R.string.action_open))
                                    }
                                    IconButton(onClick = { deleteFor = r }) {
                                        Icon(LsIcons.Delete, stringResource(R.string.action_delete))
                                    }
                                    IconButton(onClick = { menuFor = r }) { Icon(LsIcons.More, stringResource(R.string.action_more)) }
                                }
                            }
                            Row {
                                TextButton(onClick = { act.forward(files) }) { Text(stringResource(R.string.action_forward_all)) }
                            }
                        }
                    }
                }
            }
            if (groupsAll.size > 4) {
                item(key = "recv-more") {
                    TextButton(
                        onClick = { showAllReceived = !showAllReceived },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(if (showAllReceived) R.string.tap_to_collapse
                            else R.string.tap_to_show_all, groupsAll.size - 4))
                    }
                }
            }
        }
    }
    menuFor?.let { r ->
        val f = File(r.path)
        var confirmDel by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { menuFor = null }, title = { Text(r.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Text(stringResource(R.string.received_meta, human(r.size), r.fromName, clock(r.createdAt)), style = MaterialTheme.typography.bodySmall)
                    Text(r.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    if (confirmDel) Text(stringResource(R.string.confirm_delete_file), color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = f.isFile, onClick = { act.openFile(f); menuFor = null }) { Text(stringResource(R.string.action_open)) }
                        TextButton(enabled = f.isFile, onClick = { act.forward(listOf(f)); menuFor = null }) { Text(stringResource(R.string.action_forward)) }
                        TextButton(enabled = f.isFile, onClick = { act.shareFile(f); menuFor = null }) { Text(stringResource(R.string.action_share)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { if (confirmDel) { hub.deleteReceived(r); menuFor = null } else confirmDel = true }) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { menuFor = null }) { Text(stringResource(R.string.action_close)) } })
    }
    preview?.let { (files, start) -> PreviewDialog(files, start, act) { preview = null } }
    deleteFor?.let { r ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text(r.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(stringResource(R.string.confirm_delete_record), style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        hub.removeReceivedRecord(r)
                        UiState.toast.value = S(R.string.toast_record_removed)
                        deleteFor = null
                    }) { Text(stringResource(R.string.action_remove_record)) }
                    TextButton(onClick = {
                        hub.deleteReceived(r)
                        UiState.toast.value = S(R.string.toast_file_removed)
                        deleteFor = null
                    }) { Text(stringResource(R.string.action_delete_file), color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    if (qrBig) AlertDialog(onDismissRequest = { qrBig = false }, title = { Text(stringResource(R.string.qr_big_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                QrImage(qrText, Modifier.size(260.dp))
                Text(qrText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { TextButton(onClick = { act.shareText(qrText); qrBig = false }) { Text(stringResource(R.string.action_share_link)) } },
        dismissButton = { TextButton(onClick = { qrBig = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun FileBadge(r: ReceivedRow, f: File, modifier: Modifier, size: androidx.compose.ui.unit.Dp = 16.dp) {
    when {
        LsIcons.isConflict(r.name) -> StatusBadge(Status.CONFLICT, modifier, size)
        !f.isFile -> StatusBadge(Status.FAILED, modifier, size)
        !r.read -> StatusBadge(Status.UNREAD, modifier, size)
    }
}

@Composable
private fun QrImage(text: String, modifier: Modifier) {
    val bmp = remember(text) { runCatching { Qr.bitmap(text) }.getOrNull() }
    if (bmp != null) androidx.compose.foundation.Image(bmp.asImageBitmap(), stringResource(R.string.cd_qr), modifier.clip(RoundedCornerShape(8.dp)))
}

private val URL_RE = Regex("(https?://[^\\s]+|www\\.[^\\s]+)", RegexOption.IGNORE_CASE)

@Composable
private fun MessageCard(act: MainActivity, hub: Hub, m: ChatMessage, cardStyle: CardStyle) {
    var expanded by remember { mutableStateOf(false) }
    val url = remember(m.content) { URL_RE.find(m.content)?.value }
    StyleCard(cardStyle, Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { expanded = !expanded }) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LsIcons.Message, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(m.peerName, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (m.type == "file-text") Tag(stringResource(R.string.tag_long_text))
                Spacer(Modifier.width(6.dp))
                Text(clock(m.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            if (m.type == "file-text" && !m.path.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    java.io.File(m.path).name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(m.content, maxLines = if (expanded) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
                color = if (url != null && m.content.trim() == url) MaterialTheme.colorScheme.primary else Color.Unspecified)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { act.copyText(m.content) }) { Text(stringResource(R.string.action_copy)) }
                if (url != null) TextButton(onClick = { act.openUrl(url) }) { Text(stringResource(R.string.action_open_link)) }
                TextButton(onClick = { act.shareText(m.content) }) { Text(stringResource(R.string.action_forward)) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { hub.deleteMessage(m) }) { Icon(LsIcons.Delete, stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.outline) }
            }
        }
    }
}
@Composable
private fun SendPage(act: MainActivity, hub: Hub) {
    val tick by hub.tick.collectAsState()
    LaunchedEffect(tick) { }
    val values by LocalSyncApp.settings.values.collectAsState()
    val cardStyle = cardStyleOf(values[SettingsRegistry.cardStyle.key] ?: SettingsRegistry.cardStyle.default)
    val sendingLive by hub.sendingLive.collectAsState()
    var showManual by remember { mutableStateOf(false) }
    var showAllHistory by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { act.addUris(it) }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> u?.let { act.addTree(it) } }
    val tasks by hub.queue.tasks.collectAsState()
    val discovered = hub.discovered()
    val known = hub.knownDevices()
    val devices = discovered + known.filter { k -> discovered.none { it.deviceId == k.id } }.map { k ->
        val u = runCatching { java.net.URL(k.addr) }.getOrNull()
        DiscoveredDevice(k.id, k.alias, k.fp, k.pub, u?.host ?: "", u?.port ?: Hub.PORT, 0, "saved", "", k.app)
    }
    val sel = UiState.selection
    var text by UiState.text
    val chat by hub.chat.collectAsState()
    val outgoing = chat.filter { !it.incoming }.take(5)
    val net by hub.network.collectAsState()
    var multi by rememberSaveable { mutableStateOf(false) }
    val picked = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    fun dispatch(targets: List<DiscoveredDevice>): Boolean {
        if (sel.isEmpty() && text.isBlank()) { UiState.toast.value = S(R.string.toast_pick_first); return false }
        val files = sel.toList()
        val rel = files.map { UiState.relPaths[it.absolutePath] ?: "" }.takeIf { r -> r.any { it.isNotEmpty() } }
        if (targets.size == 1) {
            val d = targets[0]
            if (files.isNotEmpty()) hub.send(d, files, rel)
            if (text.isNotBlank()) hub.sendText(d, text)
        } else {
            M3State.broadcastGroup.value = hub.broadcast(targets, files, rel, text)
        }
        if (files.isNotEmpty()) UiState.detachSelection()
        text = ""
        UiState.toast.value = S(R.string.toast_queued)
        return true
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { SectionTitle(stringResource(R.string.sec_pick)) }
        if (UiState.clipImage.value) item {
            StyleCard(cardStyle, itemMotion().appear().fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.paste_copied_image), modifier = Modifier.weight(1f))
                    IconButton(onClick = { act.paste() }) { Icon(LsIcons.Paste, stringResource(R.string.action_paste)) }
                    IconButton(onClick = { UiState.clipImage.value = false }) { Icon(LsIcons.Close, stringResource(R.string.action_close)) }
                }
            }
        }
        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    if (sel.isEmpty()) {
                        if (UiState.preparing.value) Box(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                        else Text(stringResource(R.string.nothing_selected), color = MaterialTheme.colorScheme.outline)
                    } else {
                        Text(pluralStringResource(R.plurals.files_and_size, sel.size, sel.size, human(sel.sumOf { it.length() })), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        sel.forEach { f ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(LsIcons.forFile(f), null, Modifier.size(16.dp), tint = typeTint(f))
                                Spacer(Modifier.width(6.dp))
                                Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                IconButton(onClick = { UiState.removeSelection(f) }, modifier = Modifier.size(24.dp)) {
                                    Icon(LsIcons.Close, stringResource(R.string.action_remove), Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.outline)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { picker.launch(arrayOf("*/*")) }) {
                            Icon(LsIcons.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.action_pick_files))
                        }
                        FilledTonalButton(onClick = { treePicker.launch(null) }) {
                            Icon(LsIcons.Folder, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.action_pick_folder))
                        }
                        OutlinedIconButton(onClick = { act.paste() }, enabled = act.hasClip()) { Icon(LsIcons.Paste, stringResource(R.string.action_paste)) }
                    }
                    if (sel.isNotEmpty()) TextButton(onClick = { UiState.clearSelection() }) { Text(stringResource(R.string.action_clear)) }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                        label = { Text(stringResource(R.string.text_label)) }, placeholder = { Text(stringResource(R.string.text_placeholder)) })
                    if (text.isNotEmpty()) Row {
                        Text(pluralStringResource(R.plurals.char_count, text.length, text.length), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.weight(1f).padding(top = 6.dp))
                        TextButton(onClick = { text = "" }) { Text(stringResource(R.string.action_clear)) }
                    }
                }
            }
        }
        val active = tasks.filter { !it.finished }
        val sendingEntries = sendingLive.entries.toList()
        val inCards = sendingEntries.map { it.key }.toSet()
        val taskRows = active.filter { it.id !in inCards }
        if (sendingEntries.isNotEmpty() || taskRows.isNotEmpty()) item { SectionTitle(stringResource(R.string.sec_transferring)) }
        items(sendingEntries, key = { "s" + it.key }) { (_, sn) ->
            LiveTransferCard(title = stringResource(R.string.live_sending_title, sn.peer),
                files = sn.files, done = sn.done, bytes = sn.bytes, totalBytes = sn.totalBytes,
                speedBps = sn.speedBps, cardStyle = cardStyle)
        }
        items(taskRows, key = { "a" + it.id }) { t -> Box(itemMotion().appear()) { TaskRow(hub, t, cardStyle) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.sec_nearby), Modifier.weight(1f))
                TextButton(onClick = { multi = !multi; picked.clear() }) { Text(stringResource(if (multi) R.string.action_cancel_multi else R.string.action_multi)) }
                val scanning = hub.scanning.collectAsState().value == true
                IconButton(onClick = { hub.refreshDiscovery() }, enabled = !scanning) {
                    if (scanning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(LsIcons.Refresh, stringResource(R.string.action_refresh))
                }
                IconButton(onClick = { act.scan() }) { Icon(LsIcons.Scan, stringResource(R.string.action_scan)) }
                IconButton(onClick = { showManual = true }) { Icon(LsIcons.Address, stringResource(R.string.action_by_address)) }
            }
        }
        net?.let { n -> item { Text(stringResource(R.string.current_network, n.describe()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) } }
        if (devices.isEmpty()) item {
            val scanningState = hub.scanning.collectAsState().value
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                when {
                    hub.startedAt == 0L || scanningState == true -> SkeletonList(2, Modifier.padding(16.dp))
                    scanningState == false -> Text(stringResource(R.string.scan_timeout),
                        color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(16.dp))
                    else -> Text(stringResource(R.string.searching_devices),
                        color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(16.dp))
                }
            }
        }
        if (multi) item {
            Button(enabled = picked.isNotEmpty(), modifier = Modifier.fillMaxWidth(), onClick = {
                val targets = devices.filter { it.deviceId in picked }
                if (dispatch(targets)) { multi = false; picked.clear() }
            }) {
                Text(if (picked.isEmpty()) stringResource(R.string.pick_devices) else pluralStringResource(R.plurals.send_to_n, picked.size, picked.size))
            }
        }
        items(devices, key = { it.deviceId }) { d ->
            Box(itemMotion().appear()) {
                DeviceCard(d, hub.isPaired(d.deviceId), saved = hub.isKnown(d.deviceId), offline = d.via == "saved",
                    selected = if (multi) d.deviceId in picked else null,
                    trusted = hub.isTrusted(d.deviceId),
                    cardStyle = cardStyle,
                    onTrustChange = if (hub.isPaired(d.deviceId)) ({ v -> hub.setTrusted(d.deviceId, v) }) else null) {
                    if (multi) { if (d.deviceId in picked) picked.remove(d.deviceId) else picked.add(d.deviceId) }
                    else dispatch(listOf(d))
                }
            }
        }
        val allHistory = tasks.filter { it.finished }
        val history = if (showAllHistory) allHistory else allHistory.take(5)
        if (history.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(stringResource(R.string.sec_transfer_log), Modifier.weight(1f))
                    TextButton(onClick = { hub.queue.clearHistory() }) { Text(stringResource(R.string.action_clean)) }
                }
            }
            items(history, key = { "h" + it.id }) { t -> Box(itemMotion()) { FinishedTransferRow(act, hub, t, cardStyle) } }
            if (allHistory.size > 5) {
                item(key = "hist-more") {
                    TextButton(
                        onClick = { showAllHistory = !showAllHistory },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(if (showAllHistory) R.string.tap_to_collapse
                            else R.string.tap_to_show_all, allHistory.size - 5))
                    }
                }
            }
        }
        if (outgoing.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.sec_recent_sent_text)) }
            items(outgoing, key = { "o" + it.id }) { m ->
                ListItem(
                    modifier = itemMotion(),
                    leadingContent = { StatusBadge(when (m.state) { 0 -> Status.PROGRESS; 1 -> Status.SUCCESS; else -> Status.FAILED }) },
                    headlineContent = { Text(m.content, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(stringResource(R.string.sent_text_meta, m.peerName, clock(m.createdAt),
                            stringResource(when (m.state) { 0 -> R.string.state_sending; 1 -> R.string.state_delivered; else -> R.string.state_undelivered })),
                            color = if (m.state == 2) statusColors().error else MaterialTheme.colorScheme.outline)
                    },
                    trailingContent = { if (m.state == 2) TextButton(onClick = { text = m.content; hub.deleteMessage(m) }) { Text(stringResource(R.string.action_refill)) } }
                )
            }
        }
    }
    if (showManual) AddressDialog(stringResource(R.string.send_to_address), stringResource(R.string.action_next)) { addr ->
        showManual = false
        addr?.let { a ->
            val base = "http://" + if (a.contains(':')) a else "$a:${Hub.PORT}"
            hub.probe(base) { d -> if (d == null) UiState.toast.value = S(R.string.toast_unreachable, a) }
        }
    }
}

private fun taskStatus(t: TransferTask): Status = when (t.state) {
    "succeeded" -> Status.SUCCESS
    "failed" -> Status.FAILED
    "cancelled" -> Status.OFFLINE
    else -> Status.PROGRESS
}

@Composable
fun LiveTransferCard(
    title: String, files: Int, done: Int, bytes: Long, totalBytes: Long,
    speedBps: Double = 0.0, cardStyle: CardStyle = CardStyle.OUTLINED
) {
    val p = if (totalBytes > 0) bytes.toFloat() / totalBytes else 0f
    StyleCard(cardStyle, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LsIcons.Sync, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                AnimatedPercent(p, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            LiveProgress(p, Modifier.fillMaxWidth(), statusColors().progress)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (speedBps > 1) {
                    Icon(LsIcons.Speed, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(Fmt.rate(speedBps), style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                } else {
                    Text(stringResource(R.string.measuring), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                }
                Spacer(Modifier.weight(1f))
                if (speedBps > 1 && totalBytes > bytes) {
                    val eta = ((totalBytes - bytes) / speedBps * 1000).toLong()
                    Text(Fmt.eta(eta), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                }
            }
            Spacer(Modifier.height(2.dp))
            Row {
                Text(stringResource(R.string.bytes_of, human(bytes), human(totalBytes)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.weight(1f))
                if (files > 1) Text(stringResource(R.string.live_files_count, done, files),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

@Composable
private fun taskStateText(t: TransferTask, p: Float, live: Pair<Long, Long>?): String = when (t.state) {
    "pending" -> if (t.retries > 0) stringResource(R.string.state_retry_wait, t.retries) else stringResource(R.string.state_queued)
    "transferring" -> stringResource(R.string.state_sending_pct, (p * 100).toInt()) +
            (live?.let { stringResource(R.string.sep_dot) + stringResource(R.string.bytes_of, human(it.first), human(it.second)) } ?: "")
    "succeeded" -> stringResource(R.string.state_done_at, clock(t.updatedAt))
    "cancelled" -> stringResource(R.string.state_cancelled)
    else -> stringResource(R.string.state_failed_reason, TransferQueue.errorText(t.error))
}

@Composable
private fun FinishedTransferRow(act: MainActivity, hub: Hub, t: TransferTask, cardStyle: CardStyle) {
    val files = t.files
    val status = taskStatus(t)
    val title = if (t.kind == "text")
        stringResource(R.string.task_text_to, t.peerName, t.text)
    else
        pluralStringResource(R.plurals.task_files_to, t.fileCount, t.peerName, t.fileCount)
    StyleCard(cardStyle, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(status, Modifier.pop(t.id), 20.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    Text(taskStateText(t, t.progress, null),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (t.state == "failed") statusColors().error else MaterialTheme.colorScheme.outline)
                }
                if (t.kind != "text" && files.isNotEmpty()) {
                    Text(human(files.sumOf { it.length() }), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                }
            }
            if (t.kind != "text" && files.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                files.take(3).forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Icon(LsIcons.forFile(f), null, Modifier.size(15.dp), tint = if (f.isFile) typeTint(f) else MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(6.dp))
                        Text(f.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (f.isFile) Color.Unspecified else MaterialTheme.colorScheme.outline)
                        Text(if (f.isFile) human(f.length()) else stringResource(R.string.size_moved, human(f.length())),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
                if (files.size > 3) Text(pluralStringResource(R.plurals.more_files, files.size - 3, files.size - 3),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                if (t.kind == "text" && t.text.isNotBlank()) {
                    TextButton(onClick = { UiState.text.value = t.text; UiState.openSend.value++ }) {
                        Text(stringResource(R.string.action_edit))
                    }
                    TextButton(onClick = { act.copyText(t.text) }) { Text(stringResource(R.string.action_copy)) }
                }
                val present = files.filter { it.isFile }
                if (present.isNotEmpty()) {
                    TextButton(onClick = { act.forward(present) }) { Text(stringResource(R.string.action_forward)) }
                    TextButton(onClick = { act.shareFiles(present) }) { Text(stringResource(R.string.action_share)) }
                }
                IconButton(onClick = { hub.queue.delete(t.id) }) { Icon(LsIcons.Delete, stringResource(R.string.action_delete_record)) }
            }
        }
    }
}

@Composable
private fun TaskRow(hub: Hub, t: TransferTask, cardStyle: CardStyle) {
    if (t.state == "transferring") {
        val tick by hub.tick.collectAsState()
        LaunchedEffect(tick) { }
    }
    val st = hub.queue.stats[t.id]
    if (t.state == "transferring" && st != null) return TransferPanel(hub, t, st, cardStyle)
    val live = hub.queue.live[t.id]
    val p = live?.let { (s, tot) -> if (tot > 0) s.toFloat() / tot else 0f } ?: t.progress
    val status = taskStatus(t)
    ListItem(
        modifier = Modifier.shake(if (t.state == "failed") t.updatedAt else null),
        leadingContent = { StatusBadge(status, Modifier.pop(t.state), 22.dp) },
        headlineContent = {
            Text(if (t.kind == "text") stringResource(R.string.task_text_to, t.peerName, t.text)
                else pluralStringResource(if (t.kind == "folder") R.plurals.task_folder_to else R.plurals.task_files_to, t.fileCount, t.peerName, t.fileCount),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            Column {
                Text(taskStateText(t, p, live), color = if (t.state == "failed") statusColors().error else MaterialTheme.colorScheme.outline,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (t.state == "transferring") LiveProgress(p, Modifier.fillMaxWidth().padding(top = 4.dp), statusColors().progress)
            }
        },
        trailingContent = {
            Row {
                if (t.state == "failed" || t.state == "cancelled" || t.state == "pending")
                    TextButton(onClick = { hub.queue.retry(t.id) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_retry)) }
                if (t.state == "pending") TextButton(onClick = { hub.queue.cancel(t.id) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_cancel)) }
                if (t.finished) IconButton(onClick = { hub.queue.delete(t.id) }) { Icon(LsIcons.Delete, stringResource(R.string.action_delete_record)) }
            }
        }
    )
}

@Composable
private fun TransferPanel(@Suppress("UNUSED_PARAMETER") hub: Hub, t: TransferTask, st: TransferStats, cardStyle: CardStyle) {
    var collapsed by rememberSaveable(t.id) { mutableStateOf(false) }
    val p = if (st.totalBytes > 0) st.sentBytes.toFloat() / st.totalBytes else 0f
    val rate = if (st.rateBps > 0) Fmt.rate(st.rateBps) else stringResource(R.string.measuring)
    StyleCard(cardStyle, Modifier.fillMaxWidth().clickable { collapsed = !collapsed }) {
        if (collapsed) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(Status.PROGRESS)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.panel_collapsed, t.peerName, rate, st.filesDone, st.filesTotal),
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                AnimatedPercent(p, color = MaterialTheme.colorScheme.primary)
            }
            LiveProgress(p, Modifier.fillMaxWidth(), statusColors().progress)
            return@StyleCard
        }
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.notif_sending_to, t.peerName), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(rate, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(if (st.etaMs >= 0) stringResource(R.string.eta_remaining, Fmt.eta(st.etaMs)) else "", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp))
            }
            Text(stringResource(R.string.bytes_of, human(st.sentBytes), human(st.totalBytes)) + stringResource(R.string.sep_dot) +
                    stringResource(R.string.files_progress, st.filesDone, st.filesTotal) +
                    if (st.filesTotal > 1) stringResource(R.string.sep_dot) + stringResource(R.string.current_file, st.currentFileName) else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            LiveProgress(p, Modifier.fillMaxWidth(), statusColors().progress)
            if (st.filesTotal > 1) {
                Spacer(Modifier.height(8.dp))
                st.files.take(5).forEach { (name, size, sent) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        if (size in 0..sent) StatusBadge(Status.SUCCESS, Modifier.pop(name), 14.dp)
                        else Icon(LsIcons.forFile(File(name)), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(6.dp))
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(8.dp))
                        LiveProgress(if (size > 0) sent.toFloat() / size else 1f, Modifier.width(90.dp), statusColors().progress)
                    }
                }
                if (st.filesTotal > 5) Text(pluralStringResource(R.plurals.more_files, st.filesTotal - 5, st.filesTotal - 5), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline)
            }
            Text(stringResource(R.string.tap_to_collapse), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(d: DiscoveredDevice, paired: Boolean, saved: Boolean = false, offline: Boolean = false,
                       selected: Boolean? = null,
                       trusted: Boolean = false, onTrustChange: ((Boolean) -> Unit)? = null,
                       cardStyle: CardStyle = CardStyle.OUTLINED,
                       onClick: () -> Unit) {
    StyleCard(cardStyle, Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected != null) { Checkbox(selected, { onClick() }); Spacer(Modifier.width(4.dp)) }
            DeviceAvatar(d, paired = paired, online = !offline)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(d.alias, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!paired) Tag(stringResource(R.string.fingerprint_short, d.fingerprint.take(8)))
                    Tag(stringResource(when { offline -> R.string.via_offline; d.via == "manual" -> R.string.via_manual; d.via == "subnet" -> R.string.via_subnet; d.via.contains("nsd", true) -> R.string.via_mdns; else -> R.string.via_multicast }),
                        if (offline) statusColors().offline else MaterialTheme.colorScheme.outline)
                    if (d.isLocalSend) Tag(stringResource(R.string.tag_localsend), MaterialTheme.colorScheme.tertiary, TagStyle.FILLED, LsIcons.LsSend)
                    if (saved) Tag(stringResource(R.string.tag_saved))
                    if (paired) Tag(stringResource(R.string.tag_paired), statusColors().success, TagStyle.FILLED)
                    if (paired && trusted) Tag(stringResource(R.string.tag_trusted), statusColors().success, TagStyle.OUTLINED, LsIcons.Trust)
                }
            }
            if (paired) Icon(LsIcons.Paired, stringResource(R.string.tag_paired), tint = statusColors().success)
            if (paired && onTrustChange != null) {
                Spacer(Modifier.width(6.dp))
                Switch(checked = trusted, onCheckedChange = onTrustChange, modifier = Modifier.size(38.dp))
            }
        }
    }
}

@Composable
private fun DeviceAvatar(d: DiscoveredDevice, online: Boolean, paired: Boolean = false) {
    val ctx = LocalContext.current
    val token = d.avatar
    Box {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            when {
                token.isNotBlank() && !token.startsWith(AvatarStore.PREFIX_IMG) -> Text(token, fontSize = 22.sp)
                token.startsWith(AvatarStore.PREFIX_IMG) -> {
                    val f = AvatarStore.peerCache(ctx, d.deviceId)
                    val bmp = remember(f?.absolutePath, f?.lastModified(), f?.length()) {
                        f?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath)?.asImageBitmap() }.getOrNull() }
                    }
                    if (bmp != null) androidx.compose.foundation.Image(bmp, null, Modifier.size(40.dp).clip(CircleShape))
                    else Text(AvatarStore.emojiFor(d.deviceId), fontSize = 22.sp)
                }
                else -> {
                    Text(AvatarStore.emojiFor(d.deviceId), fontSize = 22.sp)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).size(14.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (online) statusColors().success else statusColors().offline))
        }
    }
}

enum class TagStyle { FILLED, OUTLINED }

@Composable
fun Tag(text: String, color: Color = MaterialTheme.colorScheme.outline, style: TagStyle = TagStyle.OUTLINED,
        icon: ImageVector? = null) {
    val cs = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, null, Modifier.size(12.dp)); Spacer(Modifier.width(3.dp)) }
            Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Clip,
                color = when (style) { TagStyle.FILLED -> cs.surface; TagStyle.OUTLINED -> color })
        }
    }
    when (style) {
        TagStyle.FILLED -> Box(Modifier.clip(RoundedCornerShape(6.dp)).background(color).padding(horizontal = 7.dp, vertical = 2.dp)) { content() }
        TagStyle.OUTLINED -> Box(Modifier.clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.08f))
            .padding(horizontal = 7.dp, vertical = 2.dp)) { content() }
    }
}


@Composable
private fun SyncPage(act: MainActivity, hub: Hub, @Suppress("UNUSED_PARAMETER") self: () -> Unit) {
    val tick by hub.tick.collectAsState()
    LaunchedEffect(tick) { }
    var showAddFolder by remember { mutableStateOf(false) }
    var showAddFolderFor by remember { mutableStateOf<String?>(null) }
    var showManual by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var aclFor by remember { mutableStateOf<String?>(null) }
    var filterFor by remember { mutableStateOf<String?>(null) }
    var filesFor by remember { mutableStateOf<String?>(null) }
    var editFor by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showConflicts by remember { mutableStateOf(false) }
    val filters = hub.folderFilters()
    val net by hub.network.collectAsState()
    val acl = hub.folderAcl()
    val devices = hub.discovered().filter { !it.isLocalSend }
    val trusted = hub.node.trustedPeers()
    val folders = hub.folderConfigs()
    val missingTick by hub.missingFolders.collectAsState()
    val untrusted by hub.untrusted.collectAsState()
    val log = synchronized(hub.log) { hub.log.take(30).toList() }
    val values by LocalSyncApp.settings.values.collectAsState()
    val cardStyle = cardStyleOf(values[SettingsRegistry.cardStyle.key] ?: SettingsRegistry.cardStyle.default)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            val up = hub.isServiceUp()
            val starting = UiState.startingService.value
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(when {
                            up -> Status.SUCCESS
                            starting -> Status.PROGRESS
                            else -> Status.OFFLINE
                        })
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.sec_lan_service), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(when {
                                up && hub.isAsleep() -> R.string.state_sleeping
                                up -> R.string.state_discoverable
                                starting -> R.string.state_starting
                                else -> R.string.state_paused
                            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Switch(
                            checked = up,
                            enabled = !starting,
                            onCheckedChange = { on ->
                                if (on) {
                                    SyncService.start(act)
                                } else {
                                    act.startService(Intent(act, SyncService::class.java).setAction(SyncService.ACTION_PAUSE))
                                }
                            }
                        )
                    }
                    if (up) Text(hub.localAddress(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    net?.let { n -> Text(stringResource(R.string.current_network, n.describe()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.feature_transfer), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.feature_transfer_desc), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = hub.transferEnabled(),
                            onCheckedChange = { hub.setTransferEnabled(it) }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.feature_sync), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.feature_sync_desc), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = hub.syncEnabled(),
                            onCheckedChange = { hub.setSyncEnabled(it) }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.feature_share_web), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.feature_share_web_desc), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = hub.shareWebEnabled(),
                            onCheckedChange = { hub.setShareWebEnabled(it) }
                        )
                    }
                }
            }
        }
        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.last_sync), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        Text(if (hub.lastSyncAt == 0L) stringResource(R.string.never_synced) else clock(hub.lastSyncAt), fontWeight = FontWeight.SemiBold)
                        Text(hub.syncCadence(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Button(onClick = { hub.syncNowAsync(); UiState.toast.value = S(R.string.toast_syncing) }) {
                        Icon(LsIcons.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.action_sync_now))
                    }
                }
            }
        }

        item {
            val panel by produceState<Hub.SyncPanelStats?>(initialValue = null, tick) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.syncPanel() }
            }
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.sync_panel_title), fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f))
                        Text(if (hub.lastSyncAt == 0L) stringResource(R.string.never_synced) else stringResource(R.string.sync_panel_last, clock(hub.lastSyncAt)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    val p = panel
                    if (p == null) {
                        SkeletonList(2)
                    } else if (p.folders.isEmpty()) {
                        Text(stringResource(R.string.no_folders_hint), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline)
                    } else {
                        p.folders.forEach { f ->
                            HorizontalDivider()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(LsIcons.Folder, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(6.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.id, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(stringResource(R.string.sync_panel_folder,
                                            f.synced, f.scanned, human(f.syncedBytes), human(f.scannedBytes), f.pending),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (f.pending > 0) Tag(stringResource(R.string.sync_panel_pending, f.pending), statusColors().conflict, TagStyle.FILLED)
                                else Tag(stringResource(R.string.sync_panel_up_to_date), statusColors().success, TagStyle.FILLED)
                            }
                        }
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.sync_panel_total, p.totalScanned, p.totalSynced, human(p.totalBytes)),
                                    fontWeight = FontWeight.SemiBold)
                                if (p.totalScanned - p.totalSynced > 0)
                                    Text(stringResource(R.string.sync_panel_total_pending, p.totalScanned - p.totalSynced, human((p.totalBytes - p.totalSyncedBytes).coerceAtLeast(0))),
                                        style = MaterialTheme.typography.bodySmall, color = statusColors().conflict)
                                else
                                    Text(stringResource(R.string.sync_panel_all_done), style = MaterialTheme.typography.bodySmall, color = statusColors().success)
                            }
                        }
                    }
                }
            }
        }

        if (missingTick.isNotEmpty()) item {
            val ids = hub.missingFolderIds()
            if (ids.isNotEmpty()) Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.missing_folders_title), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { showAddFolderFor = ids.first() }) { Text(stringResource(R.string.action_set_up_folder)) }
                    }
                    Text(stringResource(R.string.missing_folders_body), style = MaterialTheme.typography.bodySmall)
                    ids.forEach { id ->
                        Text(id, style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                }
            }
        }
        untrusted?.let { u ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.untrusted_title, u.alias),
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                        Text(stringResource(R.string.untrusted_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = { hub.repairUntrusted() }) {
                                Text(stringResource(R.string.action_repair_pair))
                            }
                            TextButton(onClick = { hub.clearUntrusted() }) {
                                Text(stringResource(R.string.action_dismiss))
                            }
                        }
                    }
                }
            }
        }
        val conflictN = hub.conflictCount
        val pendingN = hub.pendingDownloads()
        if (conflictN > 0 && showConflicts) item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.conflict_banner_title), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showConflicts = false }) { Text(stringResource(R.string.action_got_it)) }
                    }
                    Text(stringResource(R.string.conflict_banner_body), style = MaterialTheme.typography.bodySmall)
                    hub.conflictSummary().forEach { (folder, names) ->
                        Text("$folder: ${names.take(5).joinToString(", ")}${if (names.size > 5) "…" else ""}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        } else if (conflictN > 0) item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth().clickable { showConflicts = true }
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.conflict_banner_title) + " · $conflictN", Modifier.weight(1f))
                    TextButton(onClick = { showConflicts = true }) { Text(stringResource(R.string.action_view)) }
                }
            }
        }
        if (pendingN > 0) item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                    Text(pluralStringResource(R.plurals.pending_files_count, pendingN, pendingN), Modifier.weight(1f))
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.sec_devices), Modifier.weight(1f))
                val scanning = hub.scanning.collectAsState().value == true
                IconButton(onClick = { hub.refreshDiscovery() }, enabled = !scanning) {
                    if (scanning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(LsIcons.Refresh, stringResource(R.string.action_refresh))
                }
                IconButton(onClick = { act.scan() }) { Icon(LsIcons.Scan, stringResource(R.string.action_scan_pair)) }
                IconButton(onClick = { showManual = true }) { Icon(LsIcons.Address, stringResource(R.string.action_pair_by_address)) }
            }
        }
        if (trusted.isEmpty() && devices.isEmpty()) {
            item {
                val scanningState = hub.scanning.collectAsState().value
                StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                    Column {
                        when {
                            hub.startedAt == 0L || scanningState == true -> SkeletonList(2, Modifier.padding(16.dp))
                            scanningState == false -> Text(stringResource(R.string.scan_timeout),
                                color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(16.dp))
                            else -> Text(stringResource(R.string.no_devices_hint),
                                color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(16.dp))
                        }
                    }
                }
            }
        } else {
            item {
                StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                    Column {
                        val online = devices.associateBy { it.deviceId }
                        trusted.forEachIndexed { i, p ->
                            val d = online[p.deviceId]
                            if (i > 0) HorizontalDivider()
                            ListItem(
                                modifier = itemMotion().appear(),
                                leadingContent = { if (d != null) DeviceAvatar(d, online = true, paired = true)
                                    else DeviceAvatar(DiscoveredDevice(p.deviceId, p.name, p.fingerprint, p.pub, "", Hub.PORT, 0, "saved",
                                        avatar = p.avatar), online = false, paired = true) },
                                headlineContent = { Text(p.name) },
                                supportingContent = {
                                    Text(stringResource(if (d != null) R.string.peer_online else R.string.peer_offline, p.fingerprint.take(8)),
                                        color = if (d != null) statusColors().success else MaterialTheme.colorScheme.outline)
                                },
                                trailingContent = {
                                    Row {
                                        if (d != null) TextButton(onClick = { hub.syncWith(d); UiState.toast.value = S(R.string.toast_syncing) },
                                            contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_sync)) }
                                        IconButton(onClick = { confirm = S(R.string.confirm_unpair, p.name) to { hub.unpair(p.deviceId) } }) {
                                            Icon(LsIcons.Close, stringResource(R.string.action_unpair))
                                        }
                                    }
                                }
                            )
                        }
                        val unpaired = devices.filter { d -> trusted.none { it.deviceId == d.deviceId } }
                        if (unpaired.isNotEmpty()) {
                            HorizontalDivider()
                            unpaired.forEach { d ->
                                ListItem(
                                    modifier = itemMotion().appear(),
                                    leadingContent = { DeviceAvatar(d, online = true) },
                                    headlineContent = { Text(d.alias) },
                                    supportingContent = { Text(stringResource(R.string.peer_unpaired, d.fingerprint.take(8))) },
                                    trailingContent = { FilledTonalButton(onClick = { hub.pair(d.baseUrl) }) { Text(stringResource(R.string.action_pair)) } }
                                )
                            }
                        }
                        if (trusted.isEmpty() && unpaired.isEmpty()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(stringResource(R.string.no_devices_hint), color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.sec_folders), Modifier.weight(1f))
                IconButton(onClick = { showAddFolder = true }) { Icon(LsIcons.Add, stringResource(R.string.action_add_folder)) }
            }
        }
        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column {
                    if (!act.hasAllFiles()) {
                        Row(
                            Modifier.fillMaxWidth().clickable { act.requestAllFiles() }.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.need_all_files), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                        }
                        HorizontalDivider()
                    }
                    if (folders.isEmpty()) {
                        Text(stringResource(R.string.no_folders_hint), color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(16.dp))
                    } else {
                        folders.entries.toList().forEachIndexed { i, (id, path) ->
                            if (i > 0) HorizontalDivider()
                            val a = acl[id]
                            var menuOpen by remember { mutableStateOf(false) }
                            Row(itemMotion().appear().fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(LsIcons.Folder, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Text(id, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f))
                                Box {
                                    IconButton(onClick = { menuOpen = true }) {
                                        Icon(LsIcons.More, stringResource(R.string.action_more))
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.folder_files_title, id)) },
                                            leadingIcon = { Icon(LsIcons.FolderOpen, null) },
                                            onClick = { menuOpen = false; filesFor = id })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.action_edit)) },
                                            leadingIcon = { Icon(LsIcons.Edit, null) },
                                            onClick = { menuOpen = false; editFor = id to path })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.action_filter)) },
                                            leadingIcon = { Icon(LsIcons.Filter, null) },
                                            onClick = { menuOpen = false; filterFor = id })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.action_share_with)) },
                                            leadingIcon = { Icon(LsIcons.Share, null) },
                                            onClick = { menuOpen = false; aclFor = id })
                                        HorizontalDivider()
                                        DropdownMenuItem(text = { Text(stringResource(R.string.action_remove), color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = { Icon(LsIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                            onClick = { menuOpen = false; confirm = S(R.string.confirm_remove_folder, id) to { hub.removeFolder(id) } })
                                    }
                                }
                            }
                            Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))
                            Spacer(Modifier.width(16.dp))
                            Text(when {
                                a == null -> stringResource(R.string.acl_all)
                                a.isEmpty() -> stringResource(R.string.acl_none)
                                else -> stringResource(R.string.acl_some, trusted.filter { it.deviceId in a }.joinToString(stringResource(R.string.list_sep)) { it.name }
                                    .ifEmpty { pluralStringResource(R.plurals.n_devices, a.size, a.size) })
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                            filters[id]?.let { (rules, max) ->
                                Text(stringResource(R.string.filter_summary, listOfNotNull(rules.takeIf { it.isNotEmpty() }?.joinToString(" ")?.take(60),
                                    max?.let { stringResource(R.string.filter_skip_over, human(it)) }).joinToString(stringResource(R.string.list_sep))),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }

        item { SectionTitle(stringResource(R.string.sec_log)) }
        if (log.isEmpty()) {
            item {
                StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.no_log_hint), color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(16.dp))
                }
            }
        } else {
            item {
                var logExpanded by rememberSaveable { mutableStateOf(false) }
                StyleCard(cardStyle, Modifier.fillMaxWidth().clickable { logExpanded = !logExpanded }) {
                    Column {
                        val shown = if (logExpanded) log.take(15) else log.take(3)
                        shown.forEachIndexed { i, s ->
                            if (i > 0) HorizontalDivider()
                            val isError = s.contains("fail", ignoreCase = true) || s.contains("error", ignoreCase = true)
                            val isWarn = s.contains("retry", ignoreCase = true) || s.contains("reject", ignoreCase = true)
                            Text(s, style = MaterialTheme.typography.bodySmall,
                                color = when { isError -> statusColors().error; isWarn -> statusColors().conflict; else -> MaterialTheme.colorScheme.outline },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                        if (!logExpanded && log.size > 3) {
                            HorizontalDivider()
                            Text(stringResource(R.string.tap_to_expand_log, log.size),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                    }
                }
            }
        }
    }

    if (showAddFolder) AddFolderDialog(act, hub, null) { showAddFolder = false }
    showAddFolderFor?.let { preset -> AddFolderDialog(act, hub, preset) { showAddFolderFor = null } }
    editFor?.let { (id, path) -> EditFolderDialog(act, hub, id, path) { editFor = null } }
    aclFor?.let { id -> AclDialog(hub, id, acl[id], trusted) { aclFor = null } }
    filterFor?.let { id -> FilterDialog(hub, id, filters[id]) { filterFor = null } }
    filesFor?.let { id -> FileManagerDialog(act, hub, id) { filesFor = null } }
    if (showManual) AddressDialog(stringResource(R.string.action_pair_by_address), stringResource(R.string.action_pair)) { addr ->
        showManual = false
        addr?.let { a ->
            val base = "http://" + if (a.contains(':')) a else "$a:${Hub.PORT}"
            hub.probe(base) { d ->
                if (d == null) UiState.toast.value = S(R.string.toast_unreachable, a)
                else if (!d.isLocalSend) hub.pair(d.baseUrl)
            }
        }
    }
    confirm?.let { (msg, ok) ->
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(msg) },
            confirmButton = { TextButton(onClick = { ok(); confirm = null }) { Text(stringResource(R.string.action_ok)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}

@Composable
private fun AclDialog(hub: Hub, id: String, current: Set<String>?, trusted: List<io.localsync.TrustedPeer>, close: () -> Unit) {
    var all by remember { mutableStateOf(current == null) }
    val chosen = remember { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(current ?: trusted.map { it.deviceId }) } }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.acl_title, id)) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { all = !all }) {
                    Checkbox(all, { all = it }); Text(stringResource(R.string.acl_all_future))
                }
                trusted.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = !all) {
                        if (p.deviceId in chosen) chosen.remove(p.deviceId) else chosen.add(p.deviceId)
                    }) {
                        Checkbox(all || p.deviceId in chosen, { v -> if (v) chosen.add(p.deviceId) else chosen.remove(p.deviceId) }, enabled = !all)
                        Text(p.name)
                    }
                }
                Text(stringResource(R.string.acl_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { TextButton(onClick = { hub.setFolderAccess(id, if (all) null else chosen.toSet()); close() }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}

private fun folderIdOf(path: String): String {
    val name = File(path).name.ifEmpty { "sync" }
    val sb = StringBuilder()
    for (ch in name) {
        when {
            ch.isLetterOrDigit() && ch.code < 128 -> sb.append(ch.lowercaseChar())
            ch == '-' || ch == '_' || ch == '.' -> sb.append(ch)
            ch.code > 127 -> sb.append('u').append(ch.code.toString(16))
            else -> sb.append('_')
        }
    }
    var s = sb.toString().trim('_', '.', '-')
    if (s.isEmpty()) s = "sync"
    if (s.length > 48) {
        val h = Integer.toHexString(name.hashCode()).take(6)
        s = s.take(41) + "-" + h
    }
    return s
}

@Composable
private fun AddFolderDialog(act: MainActivity, hub: Hub, presetId: String?, close: () -> Unit) {
    var id by remember(presetId) { mutableStateOf(presetId ?: "sync") }
    var idEdited by remember(presetId) { mutableStateOf(presetId != null) }
    var path by remember { mutableStateOf<String?>(null) }
    var uri by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        val p = Saf.treeToPath(act, u)
        val ok = p != null && Saf.writable(p)
        Saf.tracePick(u, p, ok)
        when {
            p == null -> err = Saf.noPathMessage(act)
            !ok -> err = Saf.notWritableMessage(act, p)
            else -> {
                Saf.persist(act, u)
                path = p; uri = u.toString(); err = null
                if (!idEdited) id = folderIdOf(p)
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.add_folder_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(id, { v -> id = v.trim(); idEdited = true },
                    label = { Text(stringResource(R.string.folder_id_label)) }, placeholder = { Text(stringResource(R.string.folder_id_placeholder)) }, singleLine = true)
                OutlinedTextField(path ?: "", { }, readOnly = true, enabled = false,
                    label = { Text(stringResource(R.string.local_path)) },
                    placeholder = { Text(stringResource(R.string.folder_pick_hint)) },
                    trailingIcon = { OutlinedIconButton(onClick = { tree.launch(null) }, modifier = Modifier.size(36.dp)) { Icon(LsIcons.Folder, stringResource(R.string.action_browse)) } })
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!Saf.hasAllFiles()) TextButton(onClick = { act.requestAllFiles() }) {
                    Text(stringResource(R.string.action_grant_all_files))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (path == null) tree.launch(null) else {
                val e = hub.addFolder(id.trim(), path!!, uri)
                if (e == null) close() else err = e
            } }) { Text(if (path == null) stringResource(R.string.action_pick_folder) else stringResource(R.string.action_add)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
private fun EditFolderDialog(act: MainActivity, hub: Hub, oldId: String, oldPath: String, close: () -> Unit) {
    var id by remember { mutableStateOf(oldId) }
    var path by remember { mutableStateOf(oldPath) }
    var uri by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        val p = Saf.treeToPath(act, u)
        val ok = p != null && Saf.writable(p)
        Saf.tracePick(u, p, ok)
        when {
            p == null -> err = Saf.noPathMessage(act)
            !ok -> err = Saf.notWritableMessage(act, p)
            else -> {
                Saf.persist(act, u)
                path = p; uri = u.toString(); err = null
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.edit_folder_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(id, { v -> id = v.trim() },
                    label = { Text(stringResource(R.string.folder_id_label)) }, singleLine = true)
                OutlinedTextField(path, { }, readOnly = true, enabled = false,
                    label = { Text(stringResource(R.string.local_path)) },
                    trailingIcon = { OutlinedIconButton(onClick = { tree.launch(null) }, modifier = Modifier.size(36.dp)) { Icon(LsIcons.Folder, stringResource(R.string.action_browse)) } })
                Text(stringResource(R.string.edit_folder_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline)
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!Saf.hasAllFiles()) TextButton(onClick = { act.requestAllFiles() }) {
                    Text(stringResource(R.string.action_grant_all_files))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (id.isBlank()) { err = S(R.string.err_folder_id); return@TextButton }
                val e = hub.editFolder(oldId, id.trim(), path, uri)
                if (e == null) close() else err = e
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } }
    )
}

object BuildConfigCompat {
    fun version(ctx: android.content.Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
}


@Composable
private fun PairingDialog(hub: Hub, p: PendingPairing) {
    var trustNew by remember(p.peerId, p.fingerprint) { mutableStateOf(false) }
    val peer = p.peerName.ifEmpty { stringResource(R.string.peer_device) }
    if (p.keyChanged && !trustNew) {
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(LsIcons.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.shake(p.fingerprint)) },
            title = { Text(stringResource(R.string.key_changed_title, peer)) },
            text = {
                Column {
                    Text(stringResource(R.string.key_changed_body))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.key_change_arrow, p.previousFingerprint.orEmpty().take(8), p.fingerprint.take(8)), fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.key_changed_hint), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { trustNew = true }) { Text(stringResource(R.string.action_trust_new), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { Button(onClick = { hub.rejectPairing(p) }) { Text(stringResource(R.string.action_cancel)) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(LsIcons.Paired, null, tint = statusColors().progress) },
        title = { Text(stringResource(R.string.pair_title, peer)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.pair_compare), textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                    PairCode(p.code, MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
                        MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.peer_fingerprint, p.fingerprint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center)
                Text(stringResource(R.string.pair_both_confirm), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { Button(onClick = { hub.confirmPairing(p, acceptKeyChange = p.keyChanged && trustNew) }) { Text(stringResource(R.string.action_match)) } },
        dismissButton = { TextButton(onClick = { hub.rejectPairing(p) }) { Text(stringResource(R.string.action_mismatch)) } }
    )
}

@Composable
private fun IncomingDialog(hub: Hub, req: Hub.OfferRequest) {
    val o = req.offer
    AlertDialog(
        onDismissRequest = { req.answer(false) },
        icon = { Icon(LsIcons.QuickSend, null, tint = statusColors().progress) },
        title = { Text(if (o.isText) stringResource(R.string.offer_text_title, o.senderName) else pluralStringResource(R.plurals.offer_files_title, o.files.size, o.senderName, o.files.size)) },
        text = {
            Column {
                Text(stringResource(R.string.total_size, human(o.files.sumOf { it.size })), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                o.files.take(8).forEach {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.forFile(File(it.name)), null, Modifier.size(14.dp), tint = typeTint(File(it.name)))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.file_with_size, it.name, human(it.size)), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (o.files.size > 8) Text(pluralStringResource(R.plurals.more_files, o.files.size - 8, o.files.size - 8), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                Text(stringResource(if (o.paired) R.string.sender_paired else R.string.sender_unpaired, o.fingerprint.take(8)),
                    style = MaterialTheme.typography.bodySmall, color = if (o.paired) statusColors().success else MaterialTheme.colorScheme.outline)
                Text(stringResource(R.string.saved_to, hub.inboxDir().absolutePath), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(end = 8.dp))
            }
        },
        confirmButton = { Button(onClick = { req.answer(true) }) { Text(stringResource(R.string.action_accept)) } },
        dismissButton = { TextButton(onClick = { req.answer(false) }) { Text(stringResource(R.string.action_reject)) } }
    )
}

@Composable
private fun AddressDialog(title: String, ok: String, done: (String?) -> Unit) {
    var a by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { done(null) },
        title = { Text(title) },
        text = { OutlinedTextField(a, { a = it.trim() }, label = { Text(stringResource(R.string.ip_port_label)) }, placeholder = { Text(stringResource(R.string.ip_placeholder)) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { done(a.ifEmpty { null }) }) { Text(ok) } },
        dismissButton = { TextButton(onClick = { done(null) }) { Text(stringResource(R.string.action_cancel)) } }
    )
}


@Composable
fun SectionTitle(s: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(s, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

// ======================= M3（4.12）=======================

object M3State {
    val broadcastGroup = mutableStateOf<String?>(null)
}

@Composable
private fun BroadcastResultDialog(hub: Hub, group: String, close: () -> Unit) {
    val tasks by hub.queue.tasks.collectAsState()
    val mine = tasks.filter { it.group == group }.sortedBy { it.peerName }
    val ok = mine.count { it.state == "succeeded" }
    val bad = mine.count { it.state == "failed" || it.state == "cancelled" }
    val n = mine.map { it.peerId }.distinct().size
    AlertDialog(onDismissRequest = close,
        title = { Text(pluralStringResource(R.plurals.send_to_n, n, n)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.broadcast_summary, ok, bad, mine.size - ok - bad), fontWeight = FontWeight.SemiBold)
                mine.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(taskStatus(t), Modifier.pop(t.state))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (t.kind == "text") stringResource(R.string.peer_text, t.peerName) else pluralStringResource(R.plurals.peer_files, t.fileCount, t.peerName, t.fileCount),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(when (t.state) {
                                "succeeded" -> stringResource(R.string.state_delivered)
                                "failed" -> if (TransferQueue.isRejected(t.error)) stringResource(R.string.err_rejected) else stringResource(R.string.state_failed_reason, TransferQueue.errorText(t.error))
                                "cancelled" -> stringResource(R.string.state_cancelled)
                                "transferring" -> stringResource(R.string.state_sending_pct, (t.progress * 100).toInt())
                                else -> if (t.retries > 0) stringResource(R.string.state_retry_wait, t.retries) else stringResource(R.string.state_queued)
                            }, style = MaterialTheme.typography.bodySmall,
                                color = if (t.state == "failed") statusColors().error else MaterialTheme.colorScheme.outline,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (t.state == "failed") TextButton(onClick = { hub.queue.retry(t.id) }) { Text(stringResource(R.string.action_retry)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun FilterDialog(hub: Hub, id: String, current: Pair<List<String>, Long?>?, close: () -> Unit) {
    var rules by remember { mutableStateOf(current?.first.orEmpty().joinToString("\n")) }
    var max by remember { mutableStateOf(current?.second) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.filter_title, id)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(rules, { rules = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    label = { Text(stringResource(R.string.filter_rules_label)) }, placeholder = { Text(stringResource(R.string.filter_rules_placeholder)) })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = {
                        val have = rules.lines().map { it.trim() }.toSet()
                        rules = (rules.lines().filter { it.isNotBlank() } + VIDEO_RULES.filter { it !in have }).joinToString("\n")
                    }, label = { Text(stringResource(R.string.filter_no_video)) })
                    AssistChip(onClick = { rules = "" }, label = { Text(stringResource(R.string.filter_clear)) })
                }
                Text(stringResource(R.string.filter_skip_large), style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf<Long?>(null, 50L shl 20, 100L shl 20, 500L shl 20).forEach { v ->
                        androidx.compose.material3.FilterChip(selected = max == v, onClick = { max = v },
                            label = { Text(if (v == null) stringResource(R.string.opt_unlimited) else stringResource(R.string.size_over, human(v))) })
                    }
                }
                Text(stringResource(R.string.filter_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { TextButton(onClick = { hub.setFolderFilters(id, rules.lines(), max); close() }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}

private val VIDEO_RULES = listOf("*.mp4", "*.mkv", "*.mov", "*.avi", "*.webm", "*.3gp", "*.m4v", "*.ts", "*.flv", "*.wmv")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileManagerDialog(act: MainActivity, hub: Hub, id: String, close: () -> Unit) {
    val root = hub.folderConfigs()[id]?.let { File(it) }
    var rel by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<Hub.FolderFile>?>(null) }
    var menuFor by remember { mutableStateOf<Hub.FolderFile?>(null) }
    var confirmDel by remember { mutableStateOf<Hub.FolderFile?>(null) }
    LaunchedEffect(rel) {
        items = null
        items = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.folderListDir(id, rel) }
    }
    val up = rel.substringBeforeLast('/').let { if (it == rel) "" else it }
    AlertDialog(onDismissRequest = close,
        title = {
            Column {
                Text(stringResource(R.string.folder_files_title, id), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (rel.isNotEmpty()) Text(rel, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            val list = items
            when {
                list == null -> SkeletonList(5)
                list.isEmpty() -> Text(stringResource(R.string.folder_files_empty),
                    color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(vertical = 12.dp))
                else -> LazyColumn(Modifier.height(420.dp)) {
                    items(list, key = { it.path }) { f ->
                        val file = root?.let { File(it, f.path) }
                        Row(Modifier.fillMaxWidth().combinedClickable(
                            onClick = {
                                if (f.dir) rel = f.path
                                else file?.let { act.openFile(it) }
                            },
                            onLongClick = { menuFor = f }
                        ).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (f.dir) LsIcons.Folder else file?.let { LsIcons.forKind(LsIcons.kindOf(it)) } ?: LsIcons.Folder, null,
                                tint = if (f.dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (f.filtered) MaterialTheme.colorScheme.outline else Color.Unspecified)
                                Text(if (f.dir) clock(f.mtime) else human(f.size),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                            }
                            if (f.filtered) {
                                Spacer(Modifier.width(6.dp))
                                Icon(LsIcons.Filter, stringResource(R.string.folder_files_block),
                                    tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_close)) } },
        dismissButton = {
            TextButton(enabled = rel.isNotEmpty(), onClick = { rel = up }) { Text(stringResource(R.string.folder_files_up)) }
        })
    menuFor?.let { f ->
        AlertDialog(onDismissRequest = { menuFor = null },
            title = { Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (f.filtered) TextButton(onClick = { hub.unblockFolderFile(id, f.path); menuFor = null })
                    { Text(stringResource(R.string.folder_files_unblock)) }
                    else TextButton(onClick = { hub.blockFolderFile(id, f.path); menuFor = null })
                    { Text(stringResource(R.string.folder_files_block)) }
                    TextButton(onClick = { confirmDel = f; menuFor = null })
                    { Text(stringResource(if (f.dir) R.string.folder_files_delete_dir else R.string.folder_files_delete), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
    confirmDel?.let { f ->
        AlertDialog(onDismissRequest = { confirmDel = null },
            text = { Text(stringResource(R.string.folder_files_confirm_delete, f.path)) },
            confirmButton = { TextButton(onClick = { hub.deleteFolderFile(id, f.path); confirmDel = null })
            { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDel = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}

@Composable
fun SentHistoryDialog(hub: Hub, close: () -> Unit) {
    var rows by remember { mutableStateOf<List<SentRow>?>(null) }
    var resendOf by remember { mutableStateOf<SentRow?>(null) }
    LaunchedEffect(Unit) { rows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.sentHistory() } }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.set_sent_history)) },
        text = {
            val list = rows
            when {
                list == null -> SkeletonList(3)
                list.isEmpty() -> Text(stringResource(R.string.history_empty), color = MaterialTheme.colorScheme.outline)
                else -> LazyColumn(Modifier.height(420.dp)) {
                    items(list, key = { it.id }) { r ->
                        Row(itemMotion().fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusBadge(if (r.result == "ok") Status.SUCCESS else if (r.result == "cancelled") Status.OFFLINE else Status.FAILED)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(if (r.kind == "text") stringResource(R.string.task_text_to, r.peerName, "")
                                    else pluralStringResource(R.plurals.history_files, r.fileCount, r.peerName, r.fileCount, human(r.bytes)),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(stringResource(R.string.history_meta, clock(r.createdAt), stringResource(when (r.result) {
                                    "ok" -> R.string.result_ok; "rejected" -> R.string.err_rejected; "cancelled" -> R.string.state_cancelled; else -> R.string.result_failed })),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (r.result == "ok") MaterialTheme.colorScheme.outline else statusColors().error)
                                if (r.kind == "text") Text(r.text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { resendOf = r }) { Text(stringResource(R.string.action_resend)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_close)) } },
        dismissButton = { TextButton(onClick = { hub.clearSentHistory(); rows = emptyList() }) { Text(stringResource(R.string.action_clear)) } })
    resendOf?.let { r ->
        DevicePickDialog(hub, stringResource(R.string.resend_to)) { targets ->
            resendOf = null
            if (targets.isNotEmpty()) {
                val err = hub.resend(r, targets)
                UiState.toast.value = err ?: S(R.string.toast_queued)
                if (err == null || targets.size > 1) close()
            }
        }
    }
}

@Composable
private fun DevicePickDialog(hub: Hub, title: String, done: (List<DiscoveredDevice>) -> Unit) {
    val discovered = hub.discovered()
    val devices = discovered + hub.knownDevices().filter { k -> discovered.none { it.deviceId == k.id } }.map { k ->
        val u = runCatching { java.net.URL(k.addr) }.getOrNull()
        DiscoveredDevice(k.id, k.alias, k.fp, k.pub, u?.host ?: "", u?.port ?: Hub.PORT, 0, "saved", "", k.app)
    }
    val picked = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    AlertDialog(onDismissRequest = { done(emptyList()) }, title = { Text(title) },
        text = {
            Column {
                if (devices.isEmpty()) Text(stringResource(R.string.no_nearby), color = MaterialTheme.colorScheme.outline)
                devices.forEach { d ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable {
                        if (d.deviceId in picked) picked.remove(d.deviceId) else picked.add(d.deviceId)
                    }) {
                        Checkbox(d.deviceId in picked, { v -> if (v) picked.add(d.deviceId) else picked.remove(d.deviceId) })
                        Text(if (d.via == "saved") stringResource(R.string.device_offline_suffix, d.alias) else d.alias)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = picked.isNotEmpty(), onClick = { done(devices.filter { it.deviceId in picked }) }) { Text(stringResource(R.string.action_send)) } },
        dismissButton = { TextButton(onClick = { done(emptyList()) }) { Text(stringResource(R.string.action_cancel)) } })
}
