package io.localsync.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

object Saf {
    private const val EXTERNAL = "com.android.externalstorage.documents"

    @Volatile
    var lastDiagnostic: String = ""
        private set

    /**
     *
     *
     * |------------------------------|----------------------------------------|
     *
     */
    fun treeToPath(uri: Uri): String? = treeToPath(null, uri)

    fun treeToPath(ctx: Context?, uri: Uri): String? {
        val auth = runCatching { uri.authority.orEmpty() }.getOrDefault("")
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
        val primary = Environment.getExternalStorageDirectory().absolutePath
        val downloadRoot = "$primary/Download"

        val path: String? = runCatching {
            if (docId.startsWith("raw:", true)) {
                val p = docId.substringAfter(':')
                if (p.startsWith("/")) return@runCatching p
            }
            if (docId.startsWith("/")) return@runCatching docId

            if (docId.equals("downloads", true)) return@runCatching downloadRoot

            if (docId.startsWith("msd:", true)) {
                val id = docId.substringAfter(':').toLongOrNull()
                if (id != null) {
                    resolveMsd(ctx, id)?.let { return@runCatching it }
                }
                trace("msd unresolved: $docId")
            }

            if (docId.contains(':')) {
                val vol = docId.substringBefore(':')
                val rel = docId.substringAfter(':')
                val base = when {
                    vol.equals("primary", true) || vol.equals("home", true) -> primary
                    File("/storage/$vol").exists() -> "/storage/$vol"
                    else -> null
                }
                if (base != null) return@runCatching if (rel.isEmpty()) base else "$base/$rel"
            }

            if (docId.isNotEmpty()) {
                val inDl = "$downloadRoot/$docId"
                if (File(inDl).isDirectory) return@runCatching inDl
                val inRoot = "$primary/$docId"
                if (File(inRoot).isDirectory) return@runCatching inRoot
            }
            null
        }.getOrNull()

        lastDiagnostic = if (path != null) "" else "authority=$auth docId=${docId.ifEmpty { "<null>" }}"
        return path?.let { normalize(it) }
    }

    private fun resolveMsd(ctx: Context?, id: Long): String? {
        val c = ctx ?: return null
        val uri = android.content.ContentUris.withAppendedId(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
        return runCatching {
            c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                if (!cur.moveToFirst()) return@use null
                fun str(name: String): String {
                    val i = cur.getColumnIndex(name)
                    return if (i < 0 || cur.isNull(i)) "" else cur.getString(i)
                }
                @Suppress("DEPRECATION")
                val data = str(android.provider.MediaStore.MediaColumns.DATA)
                if (data.startsWith("/")) return@use data
                val rel = str("relative_path")
                val name = str(android.provider.MediaStore.MediaColumns.DISPLAY_NAME)
                if (name.isEmpty()) return@use null
                val base = Environment.getExternalStorageDirectory().absolutePath
                var p = if (rel.isEmpty()) "$base/Download/$name" else "$base/$rel/$name"
                p = p.replace(Regex("/+"), "/")
                while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
                p
            }
        }.getOrNull()
    }

    private fun normalize(p: String): String {
        var s = p.trim()
        while (s.length > 1 && s.endsWith("/")) s = s.dropLast(1)
        s = s.replace(Regex("/+"), "/")
        if (s == "/sdcard" || s.startsWith("/sdcard/")) {
            s = Environment.getExternalStorageDirectory().absolutePath + s.removePrefix("/sdcard")
        }
        return s
    }

    private fun idToPath(docId: String): String? {
        val vol = docId.substringBefore(':')
        val rel = docId.substringAfter(':', "")
        val base = if (vol.equals("primary", true)) Environment.getExternalStorageDirectory().absolutePath else "/storage/$vol"
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    fun pathToTreeUri(path: String): Uri? {
        val prim = Environment.getExternalStorageDirectory().absolutePath
        val id = when {
            path == prim -> "primary:"
            path.startsWith("$prim/") -> "primary:" + path.removePrefix("$prim/")
            path.startsWith("/storage/") -> path.removePrefix("/storage/").let { it.substringBefore('/') + ":" + it.substringAfter('/', "") }
            else -> return null
        }
        return DocumentsContract.buildTreeDocumentUri(EXTERNAL, id)
    }

    fun persist(ctx: Context, uri: Uri) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.recoverCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    data class Entry(val uri: Uri, val relPath: String, val size: Long)

    fun listFilesRecursive(ctx: Context, tree: Uri, limit: Int = 5000): Pair<String, List<Entry>> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = queryName(ctx, DocumentsContract.buildDocumentUriUsingTree(tree, rootId))
            ?: rootId.substringAfterLast('/').substringAfter(':').ifEmpty { "folder" }
        val out = ArrayList<Entry>()
        fun walk(docId: String, rel: String, depth: Int) {
            if (depth > 32 || out.size >= limit) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            ctx.contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ), null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val id = c.getString(0); val name = c.getString(1) ?: continue
                    val mime = c.getString(2); val size = if (c.isNull(3)) 0L else c.getLong(3)
                    val safe = name.replace('/', '_').replace('\\', '_')
                    if (safe == "." || safe == "..") continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$rel/$safe", depth + 1)
                    else out += Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), "$rel/$safe", size)
                }
            }
        }
        val rootSafe = rootName.replace('/', '_')
        walk(rootId, rootSafe, 0)
        return rootSafe to out
    }

    private fun queryName(ctx: Context, doc: Uri): String? = runCatching {
        ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    fun writable(path: String): Boolean {
        val dir = File(path)
        if (!dir.isDirectory && !dir.mkdirs()) {
            trace("mkdirs failed: $path reason=${writableReason(path)}")
            return false
        }
        val probe = File(dir, ".localsync-wtest-${System.nanoTime()}")
        return try {
            java.io.FileOutputStream(probe).use { it.write(1); it.flush() }
            true
        } catch (e: Exception) {
            trace("probe write failed: $path ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            runCatching { probe.delete() }
        }
    }

    fun writableReason(path: String): String {
        if (!hasAllFiles()) return "no-permission"
        val f = File(path)
        if (!f.exists()) return "not-exist"
        if (!f.isDirectory) return "not-dir"
        return "read-only"
    }

    fun hasAllFiles(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else File(Environment.getExternalStorageDirectory(), "Android").canRead()

    fun noPathMessage(ctx: Context): String {
        val base = ctx.getString(R.string.err_no_local_path)
        val d = lastDiagnostic
        return if (d.isEmpty()) base else "$base\n($d)"
    }

    fun permissionDiagnostic(): String {
        val sdk = android.os.Build.VERSION.SDK_INT
        return if (sdk >= 30) "allFiles=${Environment.isExternalStorageManager()}"
        else "sdk=$sdk"
    }

    private val traceLines = java.util.Collections.synchronizedList(ArrayList<String>())

    fun trace(msg: String) {
        synchronized(traceLines) {
            traceLines.add("${System.currentTimeMillis()}  $msg")
            while (traceLines.size > 40) traceLines.removeAt(0)
        }
    }

    fun traceSnapshot(): List<String> = synchronized(traceLines) { traceLines.toList() }

    fun tracePick(uri: Uri, path: String?, writableOk: Boolean, error: Throwable? = null) {
        val auth = runCatching { uri.authority.orEmpty() }.getOrDefault("?")
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: "<none>"
        val f = path?.let { File(it) }
        val sb = StringBuilder()
        sb.append("pick authority=").append(auth)
        sb.append(" docId=").append(docId)
        sb.append(" path=").append(path ?: "<null>")
        if (f != null) {
            sb.append(" exists=").append(f.exists())
            sb.append(" isDir=").append(f.isDirectory)
            sb.append(" listable=").append(runCatching { f.list() != null }.getOrDefault(false))
        }
        sb.append(" writable=").append(writableOk)
        sb.append(' ').append(permissionDiagnostic())
        if (error != null) sb.append(" err=").append(error.javaClass.simpleName).append(':').append(error.message)
        trace(sb.toString())
    }

    fun notWritableMessage(ctx: Context, path: String): String = when (writableReason(path)) {
        "no-permission" -> ctx.getString(R.string.err_dir_not_writable)
        "not-exist" -> ctx.getString(R.string.err_dir_missing)
        "not-dir" -> ctx.getString(R.string.err_not_a_dir)
        else -> ctx.getString(R.string.err_dir_readonly)
    }
}
