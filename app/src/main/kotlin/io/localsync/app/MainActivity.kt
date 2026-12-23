package io.localsync.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

object UiState {
    val selection = mutableStateListOf<File>()
    val preparing = mutableStateOf(false)
    val toast = mutableStateOf<String?>(null)
    var lastRestoreError: String? = null

    data class SuccessInfo(val msg: String, val files: List<File> = emptyList(), val text: String = "")
    val successDialog = mutableStateOf<SuccessInfo?>(null)
    val text = mutableStateOf("")
    val openSend = mutableStateOf(0)
    val openTab = mutableStateOf<String?>(null)
    val relPaths = HashMap<String, String>()
    val scanned = mutableStateOf<Qr.Link?>(null)
    val showScan = mutableStateOf(false)
    val clipImage = mutableStateOf(false)
    val pasteChoice = mutableStateOf<Pair<Uri, String>?>(null)
    val showOnboarding = mutableStateOf(false)
    val permTick = androidx.compose.runtime.mutableIntStateOf(0)
    val startingService = mutableStateOf(false)

    fun clearSelection() {
         selection.forEach { f -> if (f.path.contains("/cache/send-")) f.delete() }
         detachSelection()
     }

     fun removeSelection(f: File) {
         selection.removeAll { it.absolutePath == f.absolutePath }
         relPaths.remove(f.absolutePath)
         if (f.path.contains("/cache/send-")) runCatching { f.delete() }
     }

    fun detachSelection() {
        selection.clear(); relPaths.clear()
    }
}

class MainActivity : ComponentActivity() {
    private val hub get() = LocalSyncApp.hub

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(Lang.wrap(newBase))
    }

    private fun themeMode() = Appearance.modeOf(LocalSyncApp.settings[SettingsRegistry.themeMode])

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyBars(themeMode())
        val app = LocalSyncApp.instance
        if (app.hubOrNull == null) {
            setContent {
                LocalSyncTheme {
                    StartupErrorScreen(app.hubErrorMessage())
                }
            }
            return
        }
        val onboarding = runCatching { hub.needsOnboarding() }.getOrElse { e ->
            android.util.Log.w("localsync", "needsOnboarding failed", e)
            addStartupLog(e); true
        }
        if (onboarding) UiState.showOnboarding.value = true
        else runCatching {
            if (hub.autostartEnabled()) SyncService.start(this)
            else if (hub.isServiceUp()) Notifier.relabelChannels(this)
        }.onFailure { addStartupLog(it) }
        runCatching { handleShare(intent) }.onFailure { addStartupLog(it) }
        setContent {
            LocalSyncTheme {
                val values by LocalSyncApp.settings.values.collectAsState()
                val mode = Appearance.modeOf(values[SettingsRegistry.themeMode.key] ?: "system")
                LaunchedEffect(mode) { applyBars(mode) }
                if (UiState.showOnboarding.value) OnboardingScreen(this) { name -> finishOnboarding(name) }
                else AppScreen(this)
                if (UiState.showScan.value) {
                    ScanScreen(
                        onClose = { UiState.showScan.value = false },
                        onResult = { text ->
                            UiState.showScan.value = false
                            val link = Qr.parse(text)
                            if (link == null) UiState.toast.value = S(R.string.toast_not_qr)
                            else UiState.scanned.value = link
                        }
                    )
                }
            }
        }
    }

    private fun addStartupLog(e: Throwable) {
        android.util.Log.w("localsync", "startup step failed", e)
        runCatching { LocalSyncApp.hub.addLog("startup: ${e.javaClass.simpleName}: ${e.message.orEmpty()}") }
    }

    fun finishOnboarding(name: String?) {
        hub.finishOnboarding(name)
        UiState.showOnboarding.value = false
        SyncService.start(this)
        UiState.openTab.value = "receive"
    }

    private fun applyBars(mode: Int) {
        runCatching {
            val t = android.graphics.Color.TRANSPARENT
            val style = when (mode) {
                Appearance.MODE_DARK -> androidx.activity.SystemBarStyle.dark(t)
                Appearance.MODE_LIGHT -> androidx.activity.SystemBarStyle.light(t, android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b))
                else -> androidx.activity.SystemBarStyle.auto(t, t)
            }
            enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        }
    }


    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { UiState.permTick.intValue++ }

    fun granted(p: String): Boolean = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun requestPerm(p: String) {
        if (granted(p)) { UiState.permTick.intValue++; return }
        runCatching { permLauncher.launch(p) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    fun scan() { UiState.showScan.value = true }

    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener { checkClip() }

    override fun onResume() {
        super.onResume()
        hub.uiVisible = true
        runCatching { getSystemService(android.content.ClipboardManager::class.java).addPrimaryClipChangedListener(clipListener) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClip()
    }

    override fun onPause() {
        hub.uiVisible = false
        runCatching { getSystemService(android.content.ClipboardManager::class.java).removePrimaryClipChangedListener(clipListener) }
        super.onPause()
    }


    private var lastClipSeen: String? = null

    private fun checkClip() {
        runCatching {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            val d = cm.primaryClipDescription ?: return
            val hasImage = (0 until d.mimeTypeCount).any { d.getMimeType(it).startsWith("image/") }
            val sig = d.label?.toString() + "|" + (if (Build.VERSION.SDK_INT >= 26) d.timestamp else 0L)
            if (hasImage && sig != lastClipSeen) { lastClipSeen = sig; UiState.clipImage.value = true }
        }
    }

    fun hasClip(): Boolean = runCatching { getSystemService(android.content.ClipboardManager::class.java).hasPrimaryClip() }.getOrDefault(false)

    fun paste() {
        UiState.clipImage.value = false
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        val clip = runCatching { cm.primaryClip }.getOrNull()
        if (clip == null || clip.itemCount == 0) { UiState.toast.value = S(R.string.toast_clip_empty); return }
        var image: Uri? = null
        val text = StringBuilder()
        for (i in 0 until clip.itemCount) {
            val it = clip.getItemAt(i)
            val u = it.uri
            val mime = u?.let { x -> runCatching { contentResolver.getType(x) }.getOrNull() } ?: ""
            if (u != null && (mime.startsWith("image/") || (0 until clip.description.mimeTypeCount).any { k -> clip.description.getMimeType(k).startsWith("image/") })) {
                if (image == null) image = u
            } else {
                it.coerceToText(this)?.toString()?.takeIf { t -> t.isNotBlank() }?.let { t -> if (text.isNotEmpty()) text.append('\n'); text.append(t) }
            }
        }
        when {
            image != null && text.isNotEmpty() -> UiState.pasteChoice.value = image to text.toString()
            image != null -> pasteImage(image)
            text.isNotEmpty() -> pasteText(text.toString())
            else -> UiState.toast.value = S(R.string.toast_clip_nothing)
        }
    }

    fun pasteText(t: String) {
        UiState.text.value = if (UiState.text.value.isBlank()) t else UiState.text.value + "\n" + t
    }

    fun pasteImage(u: Uri) {
        val mime = runCatching { contentResolver.getType(u) }.getOrNull() ?: "image/png"
        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        addUris(listOf(u), names = listOf("Pasted-$stamp.$ext"))
    }


    private fun contentUri(f: File): Uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
    fun openFolder(dir: File) {
        val started = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(android.net.Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                    "vnd.android.document/root")
            })
        }.isSuccess
        if (!started) {
            runCatching {
                startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                })
            }.onFailure { UiState.toast.value = S(R.string.toast_no_app) }
        }
    }

    fun openFile(f: File) {
        if (f.extension.equals("apk", ignoreCase = true)) {
            val uri = contentUri(f)
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(intent) }
                .onFailure { UiState.toast.value = S(R.string.toast_no_app) }
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(contentUri(f), Thumbs.mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (intent.resolveActivity(packageManager) == null) {
            UiState.toast.value = S(R.string.toast_no_app)
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { UiState.toast.value = S(R.string.toast_no_app) }
    }

    fun shareFiles(files: List<File>) {
        val present = files.filter { it.isFile }
        if (present.isEmpty()) return
        runCatching {
            if (present.size == 1) return shareFile(present[0])
            val uris = ArrayList<Uri>(present.size)
            val mime = Thumbs.mime(present[0])
            present.forEach { uris += contentUri(it) }
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, S(R.string.action_share)))
        }.onFailure { UiState.toast.value = S(R.string.toast_share_failed, it.message.orEmpty()) }
    }

    fun shareFile(f: File) {
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(Thumbs.mime(f))
                .putExtra(Intent.EXTRA_STREAM, contentUri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), S(R.string.action_share)))
        }.onFailure { UiState.toast.value = S(R.string.toast_share_failed, it.message.orEmpty()) }
    }

    fun exportDiagnostics() {
        CoroutineScope(Dispatchers.Main).launch {
            val f = withContext(Dispatchers.IO) { runCatching { hub.exportDiagnostics(BuildConfigCompat.version(this@MainActivity)) }.getOrNull() }
            if (f == null) { UiState.toast.value = S(R.string.toast_diag_failed); return@launch }
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, contentUri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), S(R.string.set_diag)))
            }.onFailure { UiState.toast.value = S(R.string.toast_share_failed, it.message.orEmpty()) }
        }
    }

    private var pendingBackupPassword: String? = null
    fun beginBackup(password: String) {
        pendingBackupPassword = password
        val name = Backup.defaultFileName()
        runCatching { backupPicker.launch(name) }
            .onFailure { UiState.toast.value = S(R.string.backup_failed, it.message.orEmpty()) }
    }
    private val backupPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pw = pendingBackupPassword ?: return@registerForActivityResult
        pendingBackupPassword = null
        if (uri == null) return@registerForActivityResult
        CoroutineScope(Dispatchers.Main).launch {
            UiState.preparing.value = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val tmpDir = File(cacheDir, "backup").apply { mkdirs() }
                    tmpDir.listFiles()?.forEach { it.delete() }
                    val f = File(tmpDir, Backup.defaultFileName())
                    val sum = hub.exportBackup(f, pw)
                    Backup.writeTo(this@MainActivity, uri, f)
                    sum
                }
            }
            UiState.preparing.value = false
            res.onSuccess { sum ->
                val total = human(sum.dbs.values.sum())
                hub.addLog(S(R.string.log_backup_ok, sum.deviceName.ifEmpty { sum.deviceId.take(8) }))
                lastBackupSummary = sum
                UiState.toast.value = getString(
                    R.string.backup_done_detail, total, sum.fingerprint, sum.peers, sum.folders, total)
            }.onFailure { e ->
                UiState.toast.value = S(R.string.backup_failed, e.message.orEmpty())
            }
        }
    }
    @Volatile
    var lastBackupSummary: Backup.Summary? = null

    @Volatile private var restorePassword: String? = null
    fun beginRestore(password: String) {
        restorePassword = password
        runCatching { restorePicker.launch(arrayOf("application/octet-stream", "*/*")) }
            .onFailure { UiState.toast.value = S(R.string.restore_failed, it.message.orEmpty()) }
    }
    private val restorePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { restorePassword = null; return@registerForActivityResult }
        val pw = restorePassword ?: return@registerForActivityResult
        CoroutineScope(Dispatchers.Main).launch {
            UiState.preparing.value = true
            val peeked = withContext(Dispatchers.IO) {
                runCatching {
                    val tmpDir = File(cacheDir, "restore").apply { mkdirs() }
                    tmpDir.listFiles()?.forEach { it.delete() }
                    val f = File(tmpDir, "incoming.lsbk")
                    Backup.readFrom(this@MainActivity, uri, f)
                    f to Backup.peek(f, pw)
                }
            }
            UiState.preparing.value = false
            peeked.onSuccess { (f, payload) ->
                val meta = payload.optJSONObject("meta") ?: org.json.JSONObject()
                val name = meta.optString("deviceName").ifEmpty { meta.optString("deviceId").take(8) }
                val at = meta.optLong("createdAt", 0L)
                val whenText = if (at > 0)
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(at)) else "?"
                restoreConfirm = f to getString(
                    R.string.restore_confirm_body, name, whenText, meta.optInt("peers"), meta.optInt("folders"))
                restorePeers = runCatching {
                    val arr = payload.optJSONArray("peers") ?: return@runCatching emptyList()
                    val selfFp = payload.optJSONObject("identity")?.optString("fingerprint").orEmpty()
                    val selfPub = payload.optJSONObject("identity")?.optString("public").orEmpty()
                    (0 until arr.length()).mapNotNull { i ->
                        val p = arr.optJSONObject(i) ?: return@mapNotNull null
                        val id = p.optString("deviceId")
                        val fp = p.optString("fingerprint")
                        val pub = p.optString("pub")
                        val isSelf = (selfFp.isNotEmpty() && (id == selfFp || fp == selfFp)) ||
                                (selfPub.isNotEmpty() && pub == selfPub)
                        Triple(p.optString("name").ifEmpty { id.take(8) }, fp.take(8).ifEmpty { "?" }, isSelf)
                    }
                }.getOrDefault(emptyList())
            }.onFailure { e ->
                restorePassword = null
                val msg = when (e) {
                    is IllegalArgumentException -> if (e.message?.contains("wrong password") == true)
                        getString(R.string.restore_wrong_password) else getString(R.string.restore_not_backup)
                    else -> e.message.orEmpty()
                }
                UiState.toast.value = S(R.string.restore_failed, msg)
            }
        }
    }
    var restoreConfirm: Pair<File, String>? by androidx.compose.runtime.mutableStateOf(null)

    var restorePeers: List<Triple<String, String, Boolean>> by androidx.compose.runtime.mutableStateOf(emptyList())

    fun resetSyncCache() {
        CoroutineScope(Dispatchers.Main).launch {
            UiState.preparing.value = true
            val n = withContext(Dispatchers.IO) { runCatching { hub.resetSyncCache() }.getOrDefault(0) }
            UiState.preparing.value = false
            UiState.toast.value = getString(R.string.sync_cache_reset_done, n)
        }
    }

    fun doRestore(file: File) {
        CoroutineScope(Dispatchers.Main).launch {
            val pw = restorePassword
            if (pw == null) { UiState.toast.value = S(R.string.restore_wrong_password); return@launch }
            UiState.preparing.value = true
            val result = withContext(Dispatchers.IO) { runCatching { hub.restoreBackup(file, pw) } }
            UiState.preparing.value = false
            val err = result.exceptionOrNull()
            if (err != null || result.getOrNull() != true) {
                restoreConfirm = null
                val msg = err?.message ?: UiState.lastRestoreError ?: "unknown"
                UiState.toast.value = S(R.string.restore_failed, msg)
                return@launch
            }
            restoreConfirm = null
            UiState.toast.value = S(R.string.restore_done)
            delay(900)
            Runtime.getRuntime().exit(0)
        }
    }

    fun forward(files: List<File>) {
        UiState.selection.addAll(files.filter { f -> f.isFile && UiState.selection.none { it.absolutePath == f.absolutePath } })
        UiState.openSend.value++
        hub.ensureShareReady()
    }


    fun addTree(tree: Uri) {
        UiState.preparing.value = true
        CoroutineScope(Dispatchers.Main).launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val (_, entries) = Saf.listFilesRecursive(this@MainActivity, tree)
                    val dir = File(cacheDir, "send-${System.currentTimeMillis()}")
                    entries.mapNotNull { e ->
                        runCatching {
                            val f = File(dir, e.relPath)
                            f.parentFile?.mkdirs()
                            contentResolver.openInputStream(e.uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                            f to e.relPath
                        }.getOrNull()
                    }
                }.getOrElse { emptyList() }
            }
            UiState.preparing.value = false
            if (res.isEmpty()) { UiState.toast.value = S(R.string.toast_folder_empty); return@launch }
            res.forEach { (f, rel) -> UiState.relPaths[f.absolutePath] = rel }
            UiState.selection.addAll(res.map { it.first })
            UiState.toast.value = S.plural(R.plurals.toast_folder_added, res.size, res.size)
            hub.ensureShareReady()
        }
    }

    private fun handleShare(i: Intent?) {
        i ?: return
        i.getStringExtra(Notifier.EXTRA_TAB)?.let { UiState.openTab.value = it }
        i.getStringExtra(Notifier.EXTRA_RETRY)?.let { hub.queue.retry(it) }
        if (i.action == Intent.ACTION_VIEW && i.data?.scheme.equals("localsync", true)) {
            Qr.parse(i.data.toString())?.let { UiState.scanned.value = it } ?: run { UiState.toast.value = S(R.string.toast_bad_link) }
            setIntent(Intent()); return
        }
        val uris = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        }
        if (uris.isNotEmpty()) addUris(uris)
        else if (i.action == Intent.ACTION_SEND) {
            val t = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (!t.isNullOrBlank()) {
                val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)
                UiState.text.value = if (!subject.isNullOrBlank() && !t.contains(subject)) "$subject\n$t" else t
                UiState.openSend.value++
            }
        }
        if (uris.isNotEmpty()) UiState.openSend.value++
        setIntent(Intent())
    }

    fun copyText(t: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("localsync", t))
        if (Build.VERSION.SDK_INT < 33) UiState.toast.value = S(R.string.toast_copied)
    }

    fun shareText(t: String) {
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), S(R.string.action_forward)))
        }
    }

    fun openUrl(u: String) {
        val url = if (u.startsWith("http", true)) u else "https://$u"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { UiState.toast.value = S(R.string.toast_bad_url) }
    }

    fun addUris(uris: List<Uri>, names: List<String>? = null) {
        if (uris.isEmpty()) return
        UiState.preparing.value = true
        CoroutineScope(Dispatchers.Main).launch {
            val files = withContext(Dispatchers.IO) {
                val dir = File(cacheDir, "send-${System.currentTimeMillis()}").apply { mkdirs() }
                uris.mapIndexedNotNull { idx, u ->
                    runCatching {
                        val name = names?.getOrNull(idx) ?: contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        } ?: u.lastPathSegment ?: "file"
                        val f = File(dir, name.replace('/', '_'))
                        contentResolver.openInputStream(u)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                        f
                    }.getOrNull()
                }
            }
            UiState.preparing.value = false
            if (files.isEmpty()) UiState.toast.value = S(R.string.toast_read_failed)
            UiState.selection.addAll(files.filter { f -> UiState.selection.none { it.name == f.name && it.length() == f.length() } })
            if (UiState.selection.isNotEmpty()) hub.ensureShareReady()
        }
    }


    private fun requestBasics() {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            need += Manifest.permission.POST_NOTIFICATIONS
            need += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (Build.VERSION.SDK_INT < 30) {
            need += Manifest.permission.READ_EXTERNAL_STORAGE
            need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    fun hasAllFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else requestBasics()
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(android.os.PowerManager::class.java)
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            @SuppressLint("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    fun stopService() {
        startService(Intent(this, SyncService::class.java).setAction(SyncService.ACTION_STOP))
        finish()
    }
}
