package io.localsync.app

import android.graphics.Bitmap
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object Qr {
    data class Link(val host: String, val port: Int, val deviceId: String, val fp: String, val name: String) {
        val baseUrl get() = "http://${if (host.contains(':')) "[$host]" else host}:$port"
    }

    fun link(hostPort: String, deviceId: String, fp: String, name: String): String =
        "localsync://$hostPort?id=${Uri.encode(deviceId)}&fp=${fp.take(8)}&n=${Uri.encode(name)}"

    fun parse(text: String?): Link? = runCatching {
        val u = Uri.parse(text?.trim() ?: return null)
        if (!u.scheme.equals("localsync", true)) return null
        val host = u.host ?: return null
        val port = if (u.port > 0) u.port else Hub.PORT
        Link(host, port, u.getQueryParameter("id").orEmpty(), u.getQueryParameter("fp").orEmpty(), u.getQueryParameter("n").orEmpty())
    }.getOrNull()

    fun bitmap(text: String, size: Int = 512, fg: Int = 0xFF000000.toInt(), bg: Int = 0xFFFFFFFF.toInt()): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) px[y * m.width + x] = if (m[x, y]) fg else bg
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }
}
