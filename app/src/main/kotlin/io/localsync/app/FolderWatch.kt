package io.localsync.app

import android.os.FileObserver
import java.io.File

class FolderWatch(private val onChange: (folderId: String) -> Unit) {
    private val watchers = HashMap<String, List<FileObserver>>()

    @Synchronized
    fun watch(folders: Map<String, File>) {
        (watchers.keys - folders.keys).toList().forEach { unwatch(it) }
        for ((id, root) in folders) rebuild(id, root)
    }

    @Synchronized
    fun unwatch(id: String) {
        watchers.remove(id)?.forEach { runCatching { it.stopWatching() } }
    }

    @Synchronized
    fun stop() {
        watchers.keys.toList().forEach { unwatch(it) }
    }

    @Synchronized
    private fun rebuild(id: String, root: File) {
        unwatch(id)
        if (!root.isDirectory) return
        val dirs = ArrayList<File>()
        val stack = ArrayDeque<File>().apply { add(root) }
        while (stack.isNotEmpty() && dirs.size < MAX_DIRS) {
            val d = stack.removeLast()
            dirs += d
            d.listFiles()?.forEach { c ->
                if (c.isDirectory && !c.name.startsWith(".localsync") &&
                    !java.nio.file.Files.isSymbolicLink(c.toPath())) stack.add(c)
            }
        }
        watchers[id] = dirs.map { dir -> observer(id, root, dir).also { runCatching { it.startWatching() } } }
    }

    @Suppress("DEPRECATION")
    private fun observer(id: String, root: File, dir: File): FileObserver =
        object : FileObserver(dir.absolutePath, MASK) {
            override fun onEvent(event: Int, path: String?) {
                val name = path ?: return
                if (name.startsWith(".lstmp-") || name.startsWith(".localsync") || name.startsWith(".lspart-")) return
                if (event and CREATE != 0 && File(dir, name).isDirectory) {
                    Thread { rebuild(id, root) }.start()
                }
                onChange(id)
            }
        }

    companion object {
        const val MAX_DIRS = 512
        private const val MASK = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.MOVED_FROM or
                FileObserver.DELETE or FileObserver.CREATE
    }
}
