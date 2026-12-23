package io.localsync.app

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLog {
    private const val KEEP = 10

    @Volatile
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(app, t, e) }
            if (prev != null) prev.uncaughtException(t, e) else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun dir(ctx: Context): File {
        val pub = File(
            android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS
            ),
            "localsync/crash"
        )
        if ((pub.isDirectory || runCatching { pub.mkdirs() }.getOrDefault(false)) &&
            runCatching { pub.canWrite() }.getOrDefault(false)
        ) return pub
        return File(ctx.filesDir, "crash").apply { runCatching { mkdirs() } }
    }

    fun files(ctx: Context): List<File> =
        runCatching { dir(ctx).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty() }
            .getOrDefault(emptyList())

    fun hasAny(ctx: Context): Boolean = files(ctx).isNotEmpty()

    fun clear(ctx: Context) {
        files(ctx).forEach { runCatching { it.delete() } }
    }

    fun latestText(ctx: Context): String? =
        files(ctx).firstOrNull()?.let { runCatching { it.readText() }.getOrNull() }

    private fun versionOf(ctx: Context): String = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        "${pi.versionName} (${pi.versionCode})"
    }.getOrDefault("?")

    private fun write(ctx: Context, t: Thread, e: Throwable) {
        val sw = StringWriter()
        PrintWriter(sw).use { e.printStackTrace(it) }
        val whenStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
        val text = buildString {
            appendLine("app: localsync")
            appendLine("version: ${versionOf(ctx)}")
            appendLine("time: $whenStr")
            appendLine("thread: ${t.name}")
            appendLine("sdk: ${Build.VERSION.SDK_INT}")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("abi: ${Build.SUPPORTED_ABIS.joinToString(",")}")
            appendLine("locale: ${Locale.getDefault()}")
            appendLine()
            appendLine("---- stack ----")
            appendLine(sw.toString())
        }
        val d = dir(ctx)
        val name = "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".txt"
        runCatching { File(d, name).writeText(text) }
        runCatching {
            d.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP)?.forEach { it.delete() }
        }
    }
}
