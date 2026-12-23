package io.localsync.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MediaPage(act: MainActivity, hub: Hub) {
    val ms by hub.mediaState.collectAsState()
    val values by LocalSyncApp.settings.values.collectAsState()
    val cardStyle = cardStyleOf(values[SettingsRegistry.cardStyle.key] ?: SettingsRegistry.cardStyle.default)
    val tick by hub.tick.collectAsState()
        var libDir by remember { mutableStateOf(File("")) }
        LaunchedEffect(Unit) {
            val d = withContext(Dispatchers.IO) { runCatching { hub.mediaLibDir() }.getOrNull() }
            if (d != null) libDir = d
        }

    var pickingAdd by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        u ?: return@rememberLauncherForActivityResult
        val p = Saf.treeToPath(act, u)
        val addMode = pickingAdd
        pickingAdd = false
        when {
            p == null -> UiState.toast.value = Saf.noPathMessage(act)
            addMode -> {
                if (hub.addMediaDir(p)) {
                    Saf.persist(act, u)
                    UiState.toast.value = S(R.string.media_dirs_added, p)
                    hub.rescanMedia()
                } else UiState.toast.value = S(R.string.media_dirs_dup)
            }
            hub.mediaDirList().isNotEmpty() -> {
                hub.clearMediaDirs()
                if (hub.setMediaLibDir(p)) {
                    Saf.persist(act, u)
                    UiState.toast.value = S(R.string.media_dir_changed, p)
                    libDir = hub.mediaLibDir()
                    hub.rescanMedia()
                } else UiState.toast.value = S(R.string.err_dir_not_writable)
            }
            !hub.setMediaLibDir(p) -> UiState.toast.value = S(R.string.err_dir_not_writable)
            else -> {
                Saf.persist(act, u)
                UiState.toast.value = S(R.string.media_dir_changed, p)
                libDir = hub.mediaLibDir()
                hub.rescanMedia()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Media, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.media_title), fontWeight = FontWeight.SemiBold)
                            Text(
                                when {
                                    !ms.running -> stringResource(R.string.media_off_hint)
                                    ms.files > 0 -> stringResource(R.string.media_files, ms.files)
                                    else -> stringResource(R.string.media_no_files)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 3, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(checked = ms.running, onCheckedChange = { on ->
                            LocalSyncApp.settings.set(SettingsRegistry.mediaEnabled, on)
                        })
                    }
                    if (ms.running && ms.url.isNotEmpty()) {
                        Text(stringResource(R.string.media_addr_hint), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline)
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(ms.url, style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                runCatching {
                                    act.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ms.url)))
                                }.onFailure { UiState.toast.value = it.message }
                            }) { Text(stringResource(R.string.media_open)) }
                            TextButton(onClick = {
                                act.copyText(ms.url); UiState.toast.value = S(R.string.media_copied)
                            }) { Text(stringResource(R.string.media_copy)) }
                            TextButton(onClick = {
                                act.copyText(ms.playlistUrl); UiState.toast.value = S(R.string.media_copied)
                            }) { Text(stringResource(R.string.media_playlist)) }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        Text(stringResource(R.string.share_app_title), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline)
                        Text(stringResource(R.string.share_app_hint), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline)
                        if (ms.shareUrl.isNotEmpty()) {
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(ms.shareUrl, style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                runCatching {
                                    act.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ms.shareUrl)))
                                }.onFailure { UiState.toast.value = it.message }
                            }) { Text(stringResource(R.string.share_app_open)) }
                            TextButton(onClick = {
                                act.copyText(ms.shareUrl); UiState.toast.value = S(R.string.media_copied)
                            }) { Text(stringResource(R.string.media_copy)) }
                            TextButton(onClick = { act.shareText(ms.shareUrl) }) {
                                Text(stringResource(R.string.action_share))
                            }
                        }
                    }
                }
            }
        }

        val peers = hub.discovered().filter { !it.isLocalSend }
        if (peers.isNotEmpty()) item {
            @Suppress("UNUSED_EXPRESSION") tick
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.media_peers_title), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.media_peers_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                    peers.forEach { d ->
                        val url = d.mediaUrl
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(d.alias.ifEmpty { d.host }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (url != null) stringResource(R.string.media_peer_on)
                                    else stringResource(R.string.media_peer_off),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (url != null) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline
                                )
                            }
                            if (url != null) {
                                TextButton(onClick = {
                                    runCatching {
                                        act.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                                    }.onFailure { UiState.toast.value = it.message }
                                }) { Text(stringResource(R.string.media_peer_play)) }
                            }
                            TextButton(onClick = {
                                val p = url ?: "${d.baseUrl}/"
                                act.copyText(p); UiState.toast.value = S(R.string.media_copied)
                            }) { Text(stringResource(R.string.media_copy)) }
                        }
                    }
                }
            }
        }

        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Folder, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.media_dir_title), fontWeight = FontWeight.SemiBold)
                    }
                    Text(stringResource(R.string.media_dir_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                    Text(libDir.absolutePath, style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { pickingAdd = false; picker.launch(null) }) {
                            Text(stringResource(R.string.media_dir_pick))
                        }
                        if (hub.customMediaLibDir() != null) TextButton(onClick = {
                            hub.setMediaLibDir(null)
                            libDir = hub.mediaLibDir()
                            hub.rescanMedia()
                        }) { Text(stringResource(R.string.media_dir_default)) }
                        TextButton(onClick = {
                            hub.rescanMedia()
                            UiState.toast.value = S(R.string.media_files, hub.mediaFileCount())
                        }) { Text(stringResource(R.string.media_scan)) }
                    }
                }
            }
        }

        item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(LsIcons.Folder, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.media_dirs_title), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.media_dirs_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    val extraDirs = hub.mediaDirList()
                    if (extraDirs.isEmpty()) {
                        Text(stringResource(R.string.media_dirs_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline)
                    } else {
                        extraDirs.forEach { p ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(LsIcons.Folder, null, Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.outline)
                                Spacer(Modifier.width(6.dp))
                                Text(p, style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                IconButton(onClick = {
                                    hub.removeMediaDir(p)
                                    hub.rescanMedia()
                                }, modifier = Modifier.size(26.dp)) {
                                    Icon(LsIcons.Close, stringResource(R.string.media_dirs_remove),
                                        Modifier.size(13.dp), tint = MaterialTheme.colorScheme.outline)
                                }
                            }
                        }
                    }
                    FilledTonalButton(
                        onClick = { pickingAdd = true; picker.launch(null) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(LsIcons.Add, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.media_dirs_add))
                    }
                    if (extraDirs.isNotEmpty()) {
                        TextButton(onClick = {
                            hub.clearMediaDirs()
                            hub.rescanMedia()
                        }) { Text(stringResource(R.string.media_dirs_clear)) }
                    }
                }
            }
        }

        if (ms.running && ms.files == 0) item {
            StyleCard(cardStyle, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.media_empty_title), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.media_empty_body), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline)
                    TextButton(onClick = { act.openFolder(libDir) }) {
                        Text(stringResource(R.string.media_open_folder))
                    }
                }
            }
        }
    }
}
