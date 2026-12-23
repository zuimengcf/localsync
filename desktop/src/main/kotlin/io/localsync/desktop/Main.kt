package io.localsync.desktop

import java.awt.GraphicsEnvironment
import java.io.File
import kotlin.system.exitProcess

const val VERSION = "1.0.0"

/**
 *
 * ```
 * ```
 */
fun main(args: Array<String>) {
    var data: File? = null
    var port = 53317
    var headless = false
    var autoAccept: Boolean? = null
    var verbose = false
    var name: String? = null
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--data" -> data = File(args.getOrNull(++i) ?: usage())
            "--port" -> port = args.getOrNull(++i)?.toIntOrNull() ?: usage()
            "--name" -> name = args.getOrNull(++i) ?: usage()
            "--headless", "--cli" -> headless = true
            "--auto-accept" -> autoAccept = true
            "--verbose", "-v" -> verbose = true
            "--version" -> { println("LocalSync desktop $VERSION"); return }
            "--help", "-h" -> { usage(0) }
            else -> { System.err.println("unknown option: $a"); usage() }
        }
        i++
    }
    if (!headless && GraphicsEnvironment.isHeadless()) {
        System.err.println("No display available, starting in --headless mode")
        headless = true
    }
    val hub = DesktopHub(data ?: DesktopHub.defaultDataDir(), port)
    hub.verbose = verbose
    hub.headless = headless
    name?.let { hub.rename(it) }
    autoAccept?.let { hub.setAutoAccept(it) }
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { hub.stop() } })
    hub.start()
    if (headless) Cli(hub).run() else runGui(hub)
    exitProcess(0)
}

private fun usage(code: Int = 2): Nothing {
    println(
        """
        LocalSync desktop $VERSION
        usage: java -jar localsync-desktop-$VERSION.jar [options]
          --data DIR       data directory (default: ${DesktopHub.defaultDataDir()})
          --port N         HTTP port (default 53317, falls back to a random port if busy)
          --name NAME      device name shown to other devices
          --headless       command-line mode (no window)
          --auto-accept    automatically accept quick-send from paired devices
          --verbose        print core logs
          --version
        """.trimIndent()
    )
    exitProcess(code)
}
