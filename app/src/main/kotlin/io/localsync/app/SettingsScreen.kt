package io.localsync.app


import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

import kotlinx.coroutines.withContext


const val PROJECT_URL = "https://github.com/zuimengcf/localsync"

private enum class Pane(@StringRes val title: Int, @StringRes val desc: Int, val icon: ImageVector) {
    IDENTITY(R.string.group_identity, R.string.pane_identity_desc, LsIcons.Device),
    STORAGE(R.string.group_storage, R.string.pane_storage_desc, LsIcons.Storage),
    APPEARANCE(R.string.group_appearance, R.string.pane_appearance_desc, LsIcons.Palette),
    SERVER(R.string.group_server, R.string.pane_server_desc, LsIcons.Address),
    SYNC(R.string.group_sync, R.string.pane_sync_desc, LsIcons.Sync),
    ABOUT(R.string.sec_about, R.string.pane_about_desc, LsIcons.Info),
    DEV(R.string.settings_layer_developer, R.string.pane_dev_desc, LsIcons.Developer),
    ROOT(R.string.settings_title, R.string.pane_root_desc, LsIcons.Settings);
}

@Composable
fun SettingsPage(act: MainActivity, hub: Hub, openSync: () -> Unit) {
    val repo = LocalSyncApp.settings
    val tick by hub.tick.collectAsState()
    LaunchedEffect(tick) { }
    @Suppress("UNUSED_VARIABLE") val values by repo.values.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var devOpen by rememberSaveable { mutableStateOf(true) }
    var devUnlocked by remember { mutableStateOf(hub.devUnlocked) }
    var versionTaps by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf<Layer?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showRestore by remember { mutableStateOf(false) }
    var resetSyncCache by remember { mutableStateOf(false) }
    var hasFiles by remember { mutableStateOf(act.hasAllFiles()) }
    var batteryOk by remember { mutableStateOf(act.isIgnoringBatteryOptimizations()) }
    LifecycleResumeEffect(Unit) { hasFiles = act.hasAllFiles(); batteryOk = act.isIgnoringBatteryOptimizations(); onPauseOrDispose { } }
    val info = hub.node.info()
    val r = SettingsRegistry
    val cardStyle = cardStyleOf(values[r.cardStyle.key] ?: r.cardStyle.default)

    // Two-level pane navigation: root shows group entries; each group opens its own subpage
    var pane by rememberSaveable { mutableStateOf(Pane.ROOT.name) }
    val current = Pane.valueOf(pane)
    BackHandler(enabled = current != Pane.ROOT || query.isNotBlank()) {
        if (query.isNotBlank()) query = "" else pane = Pane.ROOT.name
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (current == Pane.ROOT) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                    singleLine = true, leadingIcon = { Icon(LsIcons.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(LsIcons.Close, stringResource(R.string.action_clear)) } },
                    placeholder = { Text(stringResource(R.string.settings_search)) })
            }
            if (query.isNotBlank()) {
                // ---- search: match titles and descriptions across all groups ----
                val q = query.trim().lowercase()
                val hits = r.all.filter { s ->
                    (s.layer != Layer.DEVELOPER || devUnlocked) &&
                            (S(s.title).lowercase().contains(q) || S(s.desc).lowercase().contains(q) || s.key.contains(q))
                }
                if (hits.isEmpty()) item { Text(stringResource(R.string.settings_no_match), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline) }
                else item {
                    StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                        Column {
                            hits.forEachIndexed { i, s ->
                                if (i > 0) HorizontalDivider()
                                Box(itemMotion()) { SettingRow(act, hub, s, showLayer = true) }
                            }
                        }
                    }
                }
                return@LazyColumn
            }
            // ---- root: group entry list ----
            item {
                StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                    Column {
                        Pane.entries.filter { it != Pane.ROOT && (it != Pane.DEV || devUnlocked) }.forEachIndexed { i, p ->
                            if (i > 0) HorizontalDivider()
                            ListItem(
                                headlineContent = { Text(stringResource(p.title), fontWeight = FontWeight.SemiBold) },
                                supportingContent = { Text(stringResource(p.desc)) },
                                leadingContent = { Icon(p.icon, null, tint = MaterialTheme.colorScheme.primary) },
                                trailingContent = { Icon(LsIcons.Send, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline) },
                                modifier = Modifier.clickable { pane = p.name })
                        }
                    }
                }
            }
            // ---- root bottom: prominent exit entry ----
            item {
                StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.stop_and_exit), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) },
                        supportingContent = { Text(stringResource(R.string.stop_and_exit_desc), color = MaterialTheme.colorScheme.outline) },
                        leadingContent = { Icon(LsIcons.Exit, null, tint = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.clickable { act.stopService() })
                }
            }
        } else {
            // ---- subpage: back row + the selected group ----
            item {
                Row(Modifier.fillMaxWidth().clickable { pane = Pane.ROOT.name }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(LsIcons.Send, stringResource(R.string.action_back),
                        Modifier.size(20.dp).rotate(180f), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(current.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            when (current) {
                Pane.IDENTITY -> GroupCard(cardStyle, R.string.group_identity) {
                        SettingRow(act, hub, r.deviceName)
                        HorizontalDivider()
                        AvatarRow(act, hub)
                    }
                Pane.STORAGE -> GroupCard(cardStyle, R.string.group_storage) {
                        SettingRow(act, hub, r.inbox)
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.all_files_access)) },
                            leadingContent = { Icon(LsIcons.Storage, null) },
                            supportingContent = { Text(stringResource(if (hasFiles) R.string.state_granted else R.string.all_files_missing)) },
                            trailingContent = { if (!hasFiles) TextButton(onClick = { act.requestAllFiles() }) { Text(stringResource(R.string.action_grant)) } })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.backup_title)) },
                            leadingContent = { Icon(LsIcons.Share, null) },
                            supportingContent = { Text(stringResource(R.string.backup_desc)) },
                            modifier = Modifier.clickable { showBackup = true })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.restore_title)) },
                            leadingContent = { Icon(LsIcons.Refresh, null) },
                            supportingContent = { Text(stringResource(R.string.restore_desc)) },
                            modifier = Modifier.clickable { showRestore = true })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.sync_cache_reset_title)) },
                            leadingContent = { Icon(LsIcons.Refresh, null) },
                            supportingContent = { Text(stringResource(R.string.sync_cache_reset_desc)) },
                            modifier = Modifier.clickable { resetSyncCache = true })
                    }
                Pane.APPEARANCE -> GroupCard(cardStyle, R.string.group_appearance) {
                        SettingRow(act, hub, r.themeMode)
                        HorizontalDivider()
                        SettingRow(act, hub, r.accent)
                        HorizontalDivider()
                        SettingRow(act, hub, r.notify)
                        HorizontalDivider()
                        SettingRow(act, hub, r.language)
                        HorizontalDivider()
                        SettingRow(act, hub, r.avatarShare)
                        HorizontalDivider()
                        SettingRow(act, hub, r.autoStart)
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_battery_whitelist)) },
                            supportingContent = { Text(stringResource(if (batteryOk) R.string.battery_whitelisted else R.string.battery_not_whitelisted)) },
                            trailingContent = { if (!batteryOk) TextButton(onClick = { act.requestIgnoreBatteryOptimizations() }) { Text(stringResource(R.string.action_grant)) } })
                        HorizontalDivider()
                        SettingRow(act, hub, r.denseLayout)
                        HorizontalDivider()
                        SettingRow(act, hub, r.motion)
                        HorizontalDivider()
                        SettingRow(act, hub, r.cardStyle)
                        HorizontalDivider()
                        ResetRow(Layer.BASIC) { confirmReset = it }
                        ResetRow(Layer.ADVANCED) { confirmReset = it }
                    }
                Pane.SERVER -> GroupCard(cardStyle, R.string.group_server) {
                        SettingRow(act, hub, r.localSendCompat)
                        HorizontalDivider()
                        SettingRow(act, hub, r.autoAcceptLocalSend)
                        HorizontalDivider()
                        SettingRow(act, hub, r.deviceType)
                        HorizontalDivider()
                        ResetRow(Layer.BASIC) { confirmReset = it }
                    }
                Pane.SYNC -> GroupCard(cardStyle, R.string.group_sync) {
                        SettingRow(act, hub, r.syncMinS)
                        HorizontalDivider()
                        SettingRow(act, hub, r.syncMaxMin)
                        HorizontalDivider()
                        SettingRow(act, hub, r.rateMb)
                        HorizontalDivider()
                        SettingRow(act, hub, r.bgSlow)
                        HorizontalDivider()
                        SettingRow(act, hub, r.idleTimeoutMin)
                        HorizontalDivider()
                        SettingRow(act, hub, r.compression)
                        HorizontalDivider()
                        SettingRow(act, hub, r.confirmPolicy)
                        HorizontalDivider()
                        val n = hub.queue.tasks.collectAsState().value.count { it.finished }
                        ListItem(headlineContent = { Text(stringResource(R.string.sec_transfer_log)) },
                            leadingContent = { Icon(LsIcons.History, null) },
                            supportingContent = { Text(androidx.compose.ui.res.pluralStringResource(R.plurals.transfer_log_count, n, n)) },
                            trailingContent = { TextButton(onClick = { hub.queue.clearHistory() }) { Text(stringResource(R.string.action_clean)) } })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_sent_history)) }, supportingContent = { Text(stringResource(R.string.set_sent_history_desc)) },
                            leadingContent = { Icon(LsIcons.History, null) },
                            modifier = Modifier.clickable { showHistory = true })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_folder_rules)) },
                            supportingContent = { Text(stringResource(R.string.set_folder_rules_desc)) },
                            leadingContent = { Icon(LsIcons.Folder, null) },
                            modifier = Modifier.clickable { openSync() })
                        HorizontalDivider()
                        ResetRow(Layer.ADVANCED) { confirmReset = it }
                    }
                Pane.ABOUT -> GroupCard(cardStyle, R.string.sec_about) {
                        ListItem(headlineContent = { Text(stringResource(R.string.fingerprint)) },
                            supportingContent = { Text(info.fingerprint, fontFamily = FontFamily.Monospace) },
                            trailingContent = {
                                TextButton(onClick = {
                                    val text = S(R.string.fingerprint_export_text, hub.node.name, hub.node.deviceId, info.fingerprint)
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(android.content.Intent.EXTRA_TEXT, text)
                                    runCatching { act.startActivity(android.content.Intent.createChooser(send, null)) }
                                }) { Text(stringResource(R.string.action_export_fingerprint)) }
                            })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.key_storage)) },
                            leadingContent = { Icon(LsIcons.Paired, null) },
                            supportingContent = {
                                Text(stringResource(when {
                                    hub.keys.plainFallback -> R.string.key_storage_plain
                                    else -> R.string.key_storage_keystore
                                }))
                            })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.address)) },
                            supportingContent = { Text(if (hub.node.port > 0) hub.localAddress() else stringResource(R.string.address_offline)) })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.about_localsend)) },
                            leadingContent = { Icon(LsIcons.Sync, null) },
                            supportingContent = { Text(stringResource(if (repo[r.localSendCompat]) R.string.about_localsend_on else R.string.about_localsend_off)) })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_onboarding)) }, supportingContent = { Text(stringResource(R.string.set_onboarding_desc)) },
                            leadingContent = { Icon(LsIcons.Info, null) },
                            modifier = Modifier.clickable { UiState.showOnboarding.value = true })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.project_home)) },
                            supportingContent = { Text(PROJECT_URL, fontFamily = FontFamily.Monospace) },
                            leadingContent = { Icon(LsIcons.Sync, null) },
                            trailingContent = { Icon(LsIcons.Send, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline) },
                            modifier = Modifier.clickable {
                                runCatching {
                                    act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(PROJECT_URL)))
                                }.onFailure { UiState.toast.value = it.message }
                            })
                        HorizontalDivider()
                        // Unlock developer options by tapping the version row 4 times
                        ListItem(headlineContent = { Text(stringResource(R.string.app_name)) },
                            supportingContent = { Text(stringResource(R.string.version_line, BuildConfigCompat.version(act), Hub.PORT)) },
                            modifier = Modifier.clickable {
                                if (devUnlocked) { UiState.toast.value = S(R.string.toast_dev_already); return@clickable }
                                versionTaps++
                                if (versionTaps >= 4) { devUnlocked = true; hub.devUnlocked = true; UiState.toast.value = S(R.string.toast_dev_unlocked) }
                                else if (versionTaps >= 2) UiState.toast.value = S.plural(R.plurals.toast_dev_taps, 4 - versionTaps, 4 - versionTaps)
                            })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.stop_and_exit), color = MaterialTheme.colorScheme.error) },
                            modifier = Modifier.clickable { act.stopService() })
                    }
                Pane.DEV -> GroupCard(cardStyle, R.string.settings_layer_developer) {
                        SettingRow(act, hub, r.window)
                        HorizontalDivider()
                        SettingRow(act, hub, r.maxConns)
                        HorizontalDivider()
                        SettingRow(act, hub, r.quotaSessionMb)
                        HorizontalDivider()
                        SettingRow(act, hub, r.quotaFileMb)
                        HorizontalDivider()
                        SettingRow(act, hub, r.sessionsPerSender)
                        HorizontalDivider()
                        SettingRow(act, hub, r.maxSessions)
                        HorizontalDivider()
                        SettingRow(act, hub, r.verboseLog)
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_protocol)) },
                            leadingContent = { Icon(LsIcons.Developer, null) },
                            supportingContent = {
                                Text(stringResource(R.string.protocol_line, io.localsync.net.SyncPaths.PROTOCOL,
                                    io.localsync.net.SyncPaths.CAPS.joinToString(" ")), fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall)
                            })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_diag)) }, supportingContent = { Text(stringResource(R.string.set_diag_desc)) },
                            leadingContent = { Icon(LsIcons.Share, null) },
                            modifier = Modifier.clickable { act.exportDiagnostics() })
                        HorizontalDivider()
                        ListItem(headlineContent = { Text(stringResource(R.string.set_hide_dev)) },
                            modifier = Modifier.clickable { devUnlocked = false; hub.devUnlocked = false; versionTaps = 0; pane = Pane.ROOT.name })
                        HorizontalDivider()
                        ResetRow(Layer.DEVELOPER) { confirmReset = it }
                    }
                Pane.ROOT -> {}
            }
        }
    }
    if (resetSyncCache) AlertDialog(
        onDismissRequest = { resetSyncCache = false },
        title = { Text(stringResource(R.string.sync_cache_reset_title)) },
        text = { Text(stringResource(R.string.sync_cache_reset_body)) },
        confirmButton = {
            TextButton(onClick = {
                resetSyncCache = false
                act.resetSyncCache()
            }) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = { TextButton(onClick = { resetSyncCache = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
    if (showBackup) BackupPasswordDialog(onClose = { showBackup = false }) { pw ->
        showBackup = false
        act.beginBackup(pw)
    }
    if (showRestore) BackupPasswordDialog(restore = true, onClose = { showRestore = false }) { pw ->
        showRestore = false
        act.beginRestore(pw)
    }
    act.restoreConfirm?.let { (file, body) ->
        AlertDialog(
            onDismissRequest = { act.restoreConfirm = null; act.restorePeers = emptyList() },
            title = { Text(stringResource(R.string.restore_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(body)
                    val peers = act.restorePeers
                    if (peers.isNotEmpty()) {
                        Text(stringResource(R.string.restore_peers_title),
                            style = MaterialTheme.typography.labelMedium)
                        peers.forEach { (name, fp, isSelf) ->
                            Text(
                                if (isSelf) stringResource(R.string.restore_peer_self, name, fp)
                                else stringResource(R.string.restore_peer_row, name, fp),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelf) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (peers.any { it.third }) {
                            Text(stringResource(R.string.restore_peer_self_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { act.restorePeers = emptyList(); act.doRestore(file) }) {
                    Text(stringResource(R.string.restore_confirm_ok), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { act.restoreConfirm = null; act.restorePeers = emptyList() }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    confirmReset?.let { layer ->
        AlertDialog(onDismissRequest = { confirmReset = null },
            title = { Text(stringResource(R.string.reset_title, stringResource(layer.title))) },
            text = { Text(stringResource(R.string.reset_body)) },
            confirmButton = {
                TextButton(onClick = {
                    val langBefore = repo[SettingsRegistry.language]
                    repo.resetLayer(layer)
                    confirmReset = null
                    UiState.toast.value = S(R.string.toast_reset_done)
                    if (repo[SettingsRegistry.language] != langBefore) Lang.apply(act, repo[SettingsRegistry.language])
                }) { Text(stringResource(R.string.action_reset), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}

private fun LazyListScope.GroupCard(cardStyle: CardStyle, @StringRes title: Int, content: @Composable ColumnScope.() -> Unit) {
    item { SectionTitle(stringResource(title), Modifier.fillMaxWidth()) }
    item {
        StyleCard(cardStyle, Modifier.fillMaxWidth()) {
            Column { content() }
        }
    }
}

@Composable
private fun GroupHeader(@StringRes title: Int) {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun FoldHeader(layer: Layer, open: Boolean, experimental: Boolean, toggle: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val rot by animateFloatAsState(if (open) (if (rtl) -90f else 90f) else 0f, Motion.enter(reduced, Motion.MICRO * 2), label = "fold")
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (layer == Layer.DEVELOPER) LsIcons.Developer else LsIcons.Settings, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(layer.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
        if (experimental) { Spacer(Modifier.width(8.dp)); Tag(stringResource(R.string.tag_experimental), statusColors().conflict) }
        Spacer(Modifier.weight(1f))
        Icon(LsIcons.Send, stringResource(if (open) R.string.action_collapse else R.string.action_expand),
            Modifier.size(18.dp).rotate(rot), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun Fold(open: Boolean, content: @Composable () -> Unit) {
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(open,
        enter = if (reduced) androidx.compose.animation.EnterTransition.None else expandVertically(Motion.enter(reduced)) + fadeIn(Motion.enter(reduced)),
        exit = if (reduced) androidx.compose.animation.ExitTransition.None else shrinkVertically(Motion.exit(reduced)) + fadeOut(Motion.exit(reduced))) {
        content()
    }
}

@Composable
private fun ResetRow(layer: Layer, ask: (Layer) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
        OutlinedButton(onClick = { ask(layer) }) { Text(stringResource(R.string.reset_layer, stringResource(layer.title))) }
    }
}

private fun iconFor(s: Setting<*>): ImageVector = when (s.key.substringBefore('.')) {
    "device" -> LsIcons.Device
    "storage" -> LsIcons.Inbox
    "profile" -> LsIcons.QuickSend
    "server" -> LsIcons.Sync
    "ui" -> when (s) { SettingsRegistry.language -> LsIcons.Language; SettingsRegistry.motion -> LsIcons.Motion; SettingsRegistry.cardStyle -> LsIcons.CardStyle; else -> LsIcons.Palette }
    "notify" -> LsIcons.Notify
    "sync" -> LsIcons.Sync
    "transfer" -> if (s == SettingsRegistry.compression) LsIcons.Folder else LsIcons.Speed
    "quicksend" -> LsIcons.QuickSend
    "net", "quota" -> LsIcons.Developer
    else -> LsIcons.Settings
}

@Composable
private fun valueLabel(s: Setting<*>): String {
    val repo = LocalSyncApp.settings
    return when (s) {
        is ChoiceSetting -> stringResource(s.options.first { it.first == repo[s] }.second)
        is IntSetting -> {
            val v = repo[s]
            when {
                v == 0 && s.zeroLabel != 0 -> stringResource(s.zeroLabel)
                s.unit != 0 -> stringResource(s.unit, v)
                else -> stringResource(R.string.count_plain, v)
            }
        }
        SettingsRegistry.window -> repo[SettingsRegistry.window].let { if (it == "auto") stringResource(R.string.opt_auto) else stringResource(R.string.window_fixed, it.toInt()) }
        else -> ""
    }
}

@Composable
private fun errorText(err: Int, s: Setting<*>): String =
    if (err == R.string.err_out_of_range && s is IntSetting) stringResource(err, s.min, s.max) else stringResource(err)

@Composable
private fun SettingRow(act: MainActivity, hub: Hub, s: Setting<*>, showLayer: Boolean = false) {
    val repo = LocalSyncApp.settings
    val r = SettingsRegistry
    var dialog by remember { mutableStateOf(false) }
    val layerTag: @Composable () -> Unit = { if (showLayer) Tag(stringResource(s.layer.title)) }
    val modified = !repo.isDefault(s)
    val headline: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(s.title), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (modified && s.layer != Layer.BASIC) { Spacer(Modifier.width(6.dp)); StatusBadge(Status.UNREAD) }
            Spacer(Modifier.width(6.dp)); layerTag()
        }
    }
    when (s) {
        r.deviceName -> {
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Text(hub.node.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingContent = { Icon(LsIcons.Edit, null) }, modifier = Modifier.clickable { dialog = true })
            if (dialog) TextDialog(stringResource(s.title), hub.node.name, KeyboardType.Text, { v ->
                val t = v.trim()
                if (t.isEmpty()) R.string.err_empty_name
                else repo.set(r.deviceName, t).also { if (it == null) hub.rename(t) }
            }, s) { dialog = false }
        }
        r.inbox -> {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
                u ?: return@rememberLauncherForActivityResult
                val p = Saf.treeToPath(act, u)
                val ok = p != null && Saf.writable(p)
                Saf.tracePick(u, p, ok)
                when {
                    p == null -> UiState.toast.value = Saf.noPathMessage(act)
                    !ok -> UiState.toast.value = Saf.notWritableMessage(act, p)
                    else -> { Saf.persist(act, u); hub.setInbox(p); UiState.toast.value = S(R.string.toast_inbox_changed, p) }
                }
            }
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Text(hub.inboxDir().absolutePath, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (hub.customInbox() != null) TextButton(onClick = { hub.setInbox(null) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_default), style = MaterialTheme.typography.labelLarge) }
                        TextButton(onClick = { picker.launch(null) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_change), style = MaterialTheme.typography.labelLarge) }
                    }
                })
        }
        r.themeMode -> ThemeModeRow(headline)
        r.accent -> AccentRow(headline)
        r.language -> {
            var open by remember { mutableStateOf(false) }
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Text(stringResource(s.desc)) },
                trailingContent = { ValueDropdown(valueLabel(s), open, { open = it }) {
                    r.language.options.forEach { (id, label) ->
                        DropdownMenuItem(text = { Text(stringResource(label), color = if (id == repo[r.language]) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                            onClick = { open = false; if (id != repo[r.language]) Lang.apply(act, id) })
                    }
                } },
                modifier = Modifier.clickable { open = true })
        }
        is BoolSetting -> ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
            supportingContent = { Text(stringResource(s.desc)) },
            trailingContent = { Switch(repo[s], { repo.set(s, it) }) },
            modifier = Modifier.clickable { repo.set(s, !repo[s]) })
        is ChoiceSetting -> {
            var open by remember { mutableStateOf(false) }
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Text(stringResource(s.desc)) },
                trailingContent = { ValueDropdown(valueLabel(s), open, { open = it }) {
                    s.options.forEach { (id, label) ->
                        DropdownMenuItem(text = { Text(stringResource(label), color = if (id == repo[s]) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                            onClick = { open = false; if (id != repo[s]) repo.set(s, id) })
                    }
                } },
                modifier = Modifier.clickable { open = true })
        }
        is IntSetting -> {
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Column { Text(valueLabel(s), color = MaterialTheme.colorScheme.primary); Text(stringResource(s.desc)) } },
                modifier = Modifier.clickable { dialog = true })
            if (dialog) IntDialog(s) { dialog = false }
        }
        r.window -> {
            ListItem(headlineContent = headline, leadingContent = { Icon(LsIcons.Speed, null) },
                supportingContent = { Column { Text(valueLabel(s), color = MaterialTheme.colorScheme.primary); Text(stringResource(s.desc)) } },
                modifier = Modifier.clickable { dialog = true })
            if (dialog) WindowDialog { dialog = false }
        }
        r.mediaDir -> {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
                u ?: return@rememberLauncherForActivityResult
                val p = Saf.treeToPath(act, u)
                when {
                    p == null -> UiState.toast.value = Saf.noPathMessage(act)
                    !hub.setMediaLibDir(p) -> UiState.toast.value = S(R.string.err_dir_not_writable)
                    else -> { Saf.persist(act, u); UiState.toast.value = S(R.string.media_dir_changed, p) }
                }
            }
            ListItem(headlineContent = headline, leadingContent = { Icon(iconFor(s), null) },
                supportingContent = { Text(hub.mediaLibDir().absolutePath, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (hub.customMediaLibDir() != null) TextButton(onClick = { hub.setMediaLibDir(null) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_default), style = MaterialTheme.typography.labelLarge) }
                        TextButton(onClick = { picker.launch(null) }, contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) { Text(stringResource(R.string.action_change), style = MaterialTheme.typography.labelLarge) }
                    }
                })
        }
        r.mediaDirs -> {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
                u ?: return@rememberLauncherForActivityResult
                val p = Saf.treeToPath(act, u)
                when {
                    p == null -> UiState.toast.value = Saf.noPathMessage(act)
                    hub.addMediaDir(p) -> { Saf.persist(act, u); UiState.toast.value = S(R.string.media_dirs_added, p) }
                    else -> UiState.toast.value = S(R.string.media_dirs_dup)
                }
            }
            val dirs = hub.mediaDirList()
            Column {
                ListItem(
                    headlineContent = headline,
                    leadingContent = { Icon(iconFor(s), null) },
                    supportingContent = {
                        Text(if (dirs.isEmpty()) stringResource(R.string.media_dirs_empty) else stringResource(s.desc),
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (dirs.isNotEmpty()) TextButton(onClick = { hub.clearMediaDirs() },
                                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                                Text(stringResource(R.string.media_dirs_clear), style = MaterialTheme.typography.labelLarge)
                            }
                            TextButton(onClick = { picker.launch(null) },
                                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                                Text(stringResource(R.string.media_dirs_add), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    })
                dirs.forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Folder, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(8.dp))
                        Text(p, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { hub.removeMediaDir(p) }, modifier = Modifier.size(28.dp)) {
                            Icon(LsIcons.Close, stringResource(R.string.media_dirs_remove), Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        }
        else -> ListItem(headlineContent = headline, supportingContent = { Text(stringResource(s.desc)) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeModeRow(headline: @Composable () -> Unit) {
    val repo = LocalSyncApp.settings
    val mode = repo[SettingsRegistry.themeMode]
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(LsIcons.Palette, null); Spacer(Modifier.width(16.dp)); headline()
        }
        Spacer(Modifier.height(6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val opts = SettingsRegistry.themeMode.options
            opts.forEachIndexed { i, (id, label) ->
                SegmentedButton(selected = mode == id, onClick = { repo.set(SettingsRegistry.themeMode, id) },
                    shape = SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(stringResource(label)) }
            }
        }
    }
}

@Composable
private fun AccentRow(headline: @Composable () -> Unit) {
    val repo = LocalSyncApp.settings
    val accent = repo[SettingsRegistry.accent]
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Spacer(Modifier.width(40.dp)); headline() }
        Spacer(Modifier.height(6.dp))
        val dark = MaterialTheme.colorScheme.background.let { (it.red + it.green + it.blue) / 3 < 0.5f }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = 40.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item {
                val sel0 = accent == 0
                Box(Modifier.size(36.dp).clip(CircleShape)
                    .background(if (sel0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { repo.set(SettingsRegistry.accent, 0) }, contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.opt_auto), fontSize = 10.sp, color = if (sel0) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(Appearance.accents.size) { i ->
                val a = Appearance.accents[i]
                val c = if (dark) a.dark else a.light
                Box(Modifier.size(36.dp).clip(CircleShape).background(c).clickable { repo.set(SettingsRegistry.accent, i + 1) },
                    contentAlignment = Alignment.Center) {
                    if (accent == i + 1) Icon(LsIcons.Check, stringResource(a.name), tint = if (dark) Appearance.OnDark
                        else androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp).pop(accent))
                }
            }
        }
        Text(stringResource(if (android.os.Build.VERSION.SDK_INT >= 31) R.string.accent_auto_hint_12 else R.string.accent_auto_hint_11),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 40.dp, top = 6.dp))
    }
}

@Composable
private fun ValueDropdown(current: String, open: Boolean, setOpen: (Boolean) -> Unit, content: @Composable () -> Unit) {
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                .clickable { setOpen(true) }
                .padding(start = 10.dp, end = 4.dp)
                .heightIn(min = 30.dp),
        ) {
            Text(current, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(LsIcons.Expand, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { setOpen(false) }) { content() }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> OptionChips(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val isSel = value == selected
            FilterChip(
                selected = isSel,
                onClick = { onSelect(value) },
                label = { Text(label) },
                leadingIcon = if (isSel) {
                    { Icon(LsIcons.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                } else null,
                border = if (isSel) FilterChipDefaults.filterChipBorder(enabled = true, selected = true)
                else FilterChipDefaults.filterChipBorder(enabled = true, selected = false),
            )
        }
    }
}

@Composable
private fun IntDialog(s: IntSetting, close: () -> Unit) {
    val repo = LocalSyncApp.settings
    var raw by remember { mutableStateOf(repo[s].toString()) }
    var err by remember { mutableStateOf<Int?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(s.title)) },
        text = {
            Column {
                OptionChips(
                    options = s.presets.map { v ->
                        v to when {
                            v == 0 && s.zeroLabel != 0 -> stringResource(s.zeroLabel)
                            s.unit != 0 -> stringResource(s.unit, v)
                            else -> stringResource(R.string.count_plain, v)
                        }
                    },
                    selected = repo[s],
                    onSelect = { v -> val e = repo.set(s, v); if (e == null) close() else err = e },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(raw, { raw = it.filter { c -> c.isDigit() || c == '-' }.take(9); err = null }, singleLine = true,
                    label = { Text(stringResource(R.string.custom_value_range, s.min, s.max)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = err != null, supportingText = { err?.let { Text(errorText(it, s)) } })
                Spacer(Modifier.height(4.dp))
                Text(stringResource(s.desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { TextButton(onClick = { val e = repo.setRaw(s, raw); if (e == null) close() else err = e }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}
@Composable
private fun WindowDialog(close: () -> Unit) {
    val repo = LocalSyncApp.settings
    val s = SettingsRegistry.window
    var raw by remember { mutableStateOf(repo[s].let { if (it == "auto") "" else it }) }
    var err by remember { mutableStateOf<Int?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(s.title)) },
        text = {
            Column {
                OptionChips(
                    options = listOf("auto", "4", "8", "16").map { v ->
                        v to (if (v == "auto") stringResource(R.string.opt_auto) else stringResource(R.string.window_fixed, v.toInt()))
                    },
                    selected = repo[s],
                    onSelect = { v -> repo.set(s, v); close() },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(raw, { raw = it.take(4); err = null }, singleLine = true,
                    label = { Text(stringResource(R.string.custom_value_range, 1, 16)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = err != null, supportingText = { err?.let { Text(stringResource(it)) } })
                Spacer(Modifier.height(4.dp))
                Text(stringResource(s.desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        },
        confirmButton = { TextButton(onClick = { val e = repo.setRaw(s, raw); if (e == null) close() else err = e }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}
@Composable
private fun TextDialog(title: String, initial: String, kb: KeyboardType, save: (String) -> Int?, s: Setting<*>, close: () -> Unit) {
    var v by remember { mutableStateOf(initial) }
    var err by remember { mutableStateOf<Int?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            OutlinedTextField(v, { v = it; err = null }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = kb),
                isError = err != null, supportingText = { err?.let { Text(errorText(it, s)) } })
        },
        confirmButton = { TextButton(onClick = { val e = save(v); if (e == null) close() else err = e }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun AvatarRow(act: MainActivity, hub: Hub) {
    val ctx = LocalContext.current
    val repo = LocalSyncApp.settings
    var picker by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        CoroutineScope(Dispatchers.IO).launch {
            val ok = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { hub.setAvatarImage(it) } != null
            }.getOrDefault(false)
            withContext(Dispatchers.Main) { UiState.toast.value = if (ok) S(R.string.toast_avatar_ok) else S(R.string.toast_avatar_fail) }
        }
    }
    val current = repo[SettingsRegistry.avatar]
    val display = if (current.isBlank()) AvatarStore.emojiFor(hub.node.deviceId)
        else if (current.startsWith(AvatarStore.PREFIX_IMG)) "" else current
    ListItem(headlineContent = { Text(stringResource(R.string.set_avatar)) },
        leadingContent = {
            Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                if (display.isNotEmpty()) Text(display, fontSize = 22.sp)
                else {
                    val f = AvatarStore.selfImage(ctx)
                    if (f != null) {
                        val bmp = remember(f) { runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() }
                        if (bmp != null) androidx.compose.foundation.Image(bmp, null, Modifier.size(40.dp).clip(CircleShape))
                        else Text("🖼️", fontSize = 22.sp)
                    } else Text("🤖", fontSize = 22.sp)
                }
            }
        },
        supportingContent = { Text(stringResource(R.string.set_avatar_desc)) },
        trailingContent = { Icon(LsIcons.Edit, null) },
        modifier = Modifier.clickable { picker = true })
    if (picker) AlertDialog(onDismissRequest = { picker = false },
        title = { Text(stringResource(R.string.set_avatar)) },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.set_avatar_emoji_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(bottom = 6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    items(AvatarStore.EMOJIS) { e ->
                        Box(Modifier.size(38.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant).clickable {
                            hub.setAvatarEmoji(e); picker = false
                        }, contentAlignment = Alignment.Center) { Text(e, fontSize = 20.sp) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { hub.setAvatarEmoji(AvatarStore.emojiFor(hub.node.deviceId)); picker = false }) {
                    Text(stringResource(R.string.action_random_avatar))
                }
                TextButton(onClick = { picker = false; launcher.launch("image/*") }) { Text(stringResource(R.string.action_upload_avatar)) }
                if (current.startsWith(AvatarStore.PREFIX_IMG)) TextButton(onClick = { hub.clearAvatar(); picker = false }) {
                    Text(stringResource(R.string.action_clear_avatar), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { picker = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun BackupPasswordDialog(restore: Boolean = false, onClose: () -> Unit, onConfirm: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<Int?>(null) }
    val tooShort = stringResource(R.string.backup_password_hint)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (restore) R.string.restore_title else R.string.backup_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!restore) {
                    Text(stringResource(R.string.backup_desc), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.backup_warn), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                } else {
                    Text(stringResource(R.string.restore_desc), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    pw, { pw = it; err = null },
                    label = { Text(stringResource(R.string.backup_password)) },
                    placeholder = { Text(tooShort) },
                    singleLine = true,
                    visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None
                        else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { show = !show }) {
                            Text(stringResource(if (show) R.string.action_hide else R.string.action_show))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (!restore) OutlinedTextField(
                    pw2, { pw2 = it; err = null },
                    label = { Text(stringResource(R.string.backup_password_confirm)) },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                err?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    pw.length < 6 -> err = R.string.backup_password_hint
                    !restore && pw != pw2 -> err = R.string.backup_password_mismatch
                    else -> onConfirm(pw)
                }
            }) { Text(stringResource(if (restore) R.string.restore_pick else R.string.action_backup_now)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } }
    )
}
