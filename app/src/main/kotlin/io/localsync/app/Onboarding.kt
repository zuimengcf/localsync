package io.localsync.app

import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
fun OnboardingScreen(act: MainActivity, done: (name: String?) -> Unit) {
    val hub = LocalSyncApp.hub
    var page by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(hub.node.name) }
    @Suppress("UNUSED_VARIABLE") val tick = UiState.permTick.intValue

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.page_of, page + 1, 3), color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f))
                TextButton(onClick = { done(name) }) { Text(stringResource(R.string.action_skip)) }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center) {
                when (page) {
                    0 -> WelcomePage()
                    1 -> NamePage(name) { name = it }
                    else -> PermissionPage(act)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { i ->
                        Box(Modifier.size(if (i == page) 10.dp else 8.dp).clip(CircleShape)
                            .background(if (i == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
                    }
                }
                if (page > 0) TextButton(onClick = { page-- }) { Text(stringResource(R.string.action_back)) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { if (page < 2) page++ else done(name) }, enabled = page != 1 || name.isNotBlank()) {
                    Text(stringResource(if (page < 2) R.string.action_next else R.string.action_get_started))
                }
            }
        }
    }
}

@Composable
private fun WelcomePage() {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).appear(), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_brand_glyph), null, Modifier.size(60.dp), tint = MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.app_name), fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.onb_tagline), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(24.dp))
        Feature(LsIcons.QuickSend, stringResource(R.string.onb_f_quick), stringResource(R.string.onb_f_quick_desc))
        Feature(LsIcons.Sync, stringResource(R.string.onb_f_sync), stringResource(R.string.onb_f_sync_desc))
        Feature(LsIcons.Scan, stringResource(R.string.onb_f_scan), stringResource(R.string.onb_f_scan_desc))
    }
}

@Composable
private fun Feature(icon: ImageVector, title: String, desc: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).appear(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NamePage(name: String, onName: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.onb_name_title), fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.onb_name_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(name, onName, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.set_device_name)) })
    }
}

private data class PermStep(val icon: ImageVector, val title: String, val why: String, val granted: Boolean, val action: (() -> Unit)?)

@Composable
private fun PermissionPage(act: MainActivity) {
    var permRefresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        permRefresh++
        onPauseOrDispose { }
    }
    @Suppress("UNUSED_VARIABLE") val refreshTick = permRefresh
    val steps = ArrayList<PermStep>()
    if (Build.VERSION.SDK_INT >= 33) {
        steps += PermStep(LsIcons.Notify, stringResource(R.string.perm_notify), stringResource(R.string.perm_notify_why),
            act.granted(Manifest.permission.POST_NOTIFICATIONS)) { act.requestPerm(Manifest.permission.POST_NOTIFICATIONS) }
        steps += PermStep(LsIcons.Device, stringResource(R.string.perm_nearby), stringResource(R.string.perm_nearby_why),
            act.granted(Manifest.permission.NEARBY_WIFI_DEVICES)) { act.requestPerm(Manifest.permission.NEARBY_WIFI_DEVICES) }
    }
    steps += PermStep(LsIcons.Folder, stringResource(R.string.perm_storage), stringResource(R.string.perm_storage_why),
        act.hasAllFiles(), null)
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.perm_title), fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.perm_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        steps.forEach { s ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp).appear()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(s.icon, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.title, fontWeight = FontWeight.SemiBold)
                        Text(s.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        s.granted -> Icon(LsIcons.Check, stringResource(R.string.state_granted), tint = statusColors().success, modifier = Modifier.pop(true))
                        s.action != null -> FilledTonalButton(onClick = s.action) { Text(stringResource(R.string.action_allow)) }
                    }
                }
            }
        }
    }
}
