package io.localsync.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.File
import java.io.FileOutputStream

object AvatarStore {
    const val AVATAR_FILE = 256

    const val PREFIX_IMG = "img:"

    val EMOJIS = listOf(
        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯",
        "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🐦", "🦆", "🦉",
        "🦄", "🐝", "🦋", "🐢", "🐙", "🦀", "🐬", "🐳", "🦈", "🦭",
        "🐊", "🦖", "🌵", "🌲", "🌻", "🌈", "⭐", "🌙", "🔥", "⚡",
        "🍎", "🍊", "🍋", "🍇", "🍓", "🍕", "🍔", "🍩", "🎂", "🍭",
        "🎈", "🎉", "🎁", "⚽", "🏀", "🎲", "🎯", "🚀", "🚗", "🚲",
        "✈️", "🚢", "🗿", "👾", "🤖", "👻", "🎃", "😎", "🧙", "🦸",
        "🧚", "🐲", "🦜", "🐬", "🦔", "🐿️", "🦡", "🦘", "🦓", "🐎",
        "🐫", "🦒", "🐘", "🦏", "🐅", "🐆", "🦓", "🐪", "🦌", "🐐"
    )

    fun dir(ctx: Context): File = File(ctx.filesDir, "avatars").apply { mkdirs() }

    fun cacheDir(ctx: Context): File = File(ctx.cacheDir, "peer-avatars").apply { mkdirs() }

    fun emojiFor(deviceId: String): String {
        if (deviceId.isEmpty()) return "🤖"
        return EMOJIS[Math.floorMod(deviceId.hashCode(), EMOJIS.size)]
    }

    fun token(ctx: Context): String? = runCatching {
        LocalSyncApp.settings[SettingsRegistry.avatar].ifEmpty { null }
    }.getOrNull()

    fun tokenForDisplay(ctx: Context): String = token(ctx) ?: emojiFor(LocalSyncApp.hub.node.deviceId)

    fun setEmoji(ctx: Context, emoji: String) {
        if (emoji in EMOJIS) LocalSyncApp.settings.set(SettingsRegistry.avatar, emoji)
        else LocalSyncApp.settings.reset(SettingsRegistry.avatar)
    }

    fun setCustom(ctx: Context, src: java.io.InputStream): String? = runCatching {
        val bmp = BitmapFactory.decodeStream(src) ?: return null
        val sq = centerCrop(bmp, AVATAR_FILE)
        val id = System.currentTimeMillis().toString(16)
        val f = File(dir(ctx), "$id.png")
        FileOutputStream(f).use { sq.compress(Bitmap.CompressFormat.PNG, 90, it) }
        LocalSyncApp.settings.set(SettingsRegistry.avatar, PREFIX_IMG + id)
        PREFIX_IMG + id
    }.getOrNull()

    private fun centerCrop(bmp: Bitmap, size: Int): Bitmap {
        val w = bmp.width; val h = bmp.height
        val s = minOf(w, h)
        val x = (w - s) / 2; val y = (h - s) / 2
        val crop = Bitmap.createBitmap(bmp, x, y, s, s)
        return if (s == size) crop else Bitmap.createScaledBitmap(crop, size, size, true).also { if (it != crop) crop.recycle() }
    }

    fun fetchPeer(ctx: Context, deviceId: String, baseUrl: String, token: String, avatarPath: String = "/localsync/avatar") {
        val id = token.removePrefix(PREFIX_IMG)
        if (id.isEmpty() || !id.matches(Regex("[0-9a-f]+"))) return
        val target = File(cacheDir(ctx), "$deviceId.png")
        try {
            val conn = java.net.URL("$baseUrl$avatarPath").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.outputStream.use { it.write(token.toByteArray()) }
            if (conn.responseCode == 200) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size in 1..(AVATAR_FILE * AVATAR_FILE * 2)) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
                    FileOutputStream(target).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                }
            }
            conn.disconnect()
        } catch (_: Exception) { }
    }

    fun peerCache(ctx: Context, deviceId: String): File? {
        val f = File(cacheDir(ctx), "$deviceId.png")
        return f.takeIf { it.isFile }
    }

    fun selfImage(ctx: Context): File? {
        val t = token(ctx) ?: return null
        if (!t.startsWith(PREFIX_IMG)) return null
        return File(dir(ctx), t.removePrefix(PREFIX_IMG) + ".png").takeIf { it.isFile }
    }

    fun clearCustom(ctx: Context) {
        selfImage(ctx)?.delete()
        LocalSyncApp.settings.reset(SettingsRegistry.avatar)
    }

    fun serveFile(ctx: Context, token: String): File? {
        if (!token.startsWith(PREFIX_IMG)) return null
        val id = token.removePrefix(PREFIX_IMG)
        if (!id.matches(Regex("[0-9a-f]+"))) return null
        return File(dir(ctx), "$id.png").takeIf { it.isFile }
    }

    fun serveBytes(ctx: Context, token: String): ByteArray? =
        serveFile(ctx, token)?.readBytes()
}