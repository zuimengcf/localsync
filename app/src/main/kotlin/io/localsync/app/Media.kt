package io.localsync.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun mime(f: File): String {
        if (f.extension.equals("apk", ignoreCase = true)) return "application/vnd.android.package-archive"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
    }

    fun isImage(f: File) = mime(f).startsWith("image/")
    fun isVideo(f: File) = mime(f).startsWith("video/")

    fun load(f: File, px: Int): Bitmap? {
        val key = f.absolutePath + "|" + f.lastModified() + "|" + px
        cache.get(key)?.let { return it }
        val b = runCatching {
            when {
                isImage(f) -> decodeSampled(f, px)
                isVideo(f) -> if (Build.VERSION.SDK_INT >= 29) ThumbnailUtils.createVideoThumbnail(f, Size(px, px), null)
                    else MediaMetadataRetriever().run { try { setDataSource(f.absolutePath); getFrameAtTime(0) } finally { release() } }
                else -> null
            }
        }.getOrNull() ?: return null
        cache.put(key, b)
        return b
    }

    private fun decodeSampled(f: File, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        var s = 1
        while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }
}

@Composable
fun Thumb(f: File, modifier: Modifier, px: Int = 256) {
    val bmp by produceState<Bitmap?>(null, f.absolutePath) { value = withContext(Dispatchers.IO) { Thumbs.load(f, px) } }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(LsIcons.forFile(f), null, Modifier.fillMaxSize(0.6f), tint = typeTint(f))
        if (Thumbs.isVideo(f) && b != null) Icon(LsIcons.Play, null, Modifier.size(28.dp), tint = Color.White)
    }
}

@Composable
fun PreviewDialog(files: List<File>, start: Int, act: MainActivity, close: () -> Unit) {
    val pager = rememberPagerState(initialPage = start) { files.size }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                val f = files[i]
                if (Thumbs.isImage(f)) ZoomImage(f)
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Thumb(f, Modifier.size(220.dp), 512)
                    IconButton(onClick = { act.openFile(f) }) { Icon(LsIcons.Play, stringResource(R.string.action_open), Modifier.size(56.dp), tint = Color.White) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(LsIcons.Close, stringResource(R.string.action_close), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(files.getOrNull(pager.currentPage)?.name.orEmpty(), color = Color.White, maxLines = 1)
                    Text(stringResource(R.string.page_of, pager.currentPage + 1, files.size), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { files.getOrNull(pager.currentPage)?.let { act.shareFile(it) } }) {
                    Icon(LsIcons.Share, stringResource(R.string.action_share), tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun ZoomImage(f: File) {
    val bmp by produceState<Bitmap?>(null, f.absolutePath) { value = withContext(Dispatchers.IO) { Thumbs.load(f, 2048) } }
    var scale by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    val b = bmp ?: return Box(Modifier.fillMaxSize())
    Image(b.asImageBitmap(), f.name, Modifier.fillMaxSize()
        .pointerInput(f) {
            detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; ox = 0f; oy = 0f } else scale = 2.5f })
        }
        .then(if (scale > 1f) Modifier.pointerInput("zoom") {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                if (scale > 1f) { ox += pan.x; oy += pan.y } else { ox = 0f; oy = 0f }
            }
        } else Modifier)
        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox, translationY = oy),
        contentScale = ContentScale.Fit)
}

@Composable
fun typeTint(f: File): Color = when (LsIcons.kindOf(f)) {
    LsIcons.FileKind.PDF -> statusColors().error
    LsIcons.FileKind.ARCHIVE -> statusColors().conflict
    LsIcons.FileKind.IMAGE, LsIcons.FileKind.VIDEO -> MaterialTheme.colorScheme.primary
    LsIcons.FileKind.AUDIO -> statusColors().success
    else -> MaterialTheme.colorScheme.outline
}
