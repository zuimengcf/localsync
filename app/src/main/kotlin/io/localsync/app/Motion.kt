package io.localsync.app

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

object Motion {
    const val MICRO = 120
    const val LIST = 200
    const val PAGE = 300
    const val SHIMMER = 1200
    val Enter = FastOutSlowInEasing
    val Exit = LinearOutSlowInEasing

    fun systemAnimationsOff(ctx: Context): Boolean = runCatching {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    fun reduced(ctx: Context, pref: String): Boolean = when (pref) {
        "reduced" -> true
        "full" -> false
        else -> systemAnimationsOff(ctx)
    }

    fun <T> enter(reduced: Boolean, ms: Int = LIST): FiniteAnimationSpec<T> = if (reduced) snap() else tween(ms, easing = Enter)
    fun <T> exit(reduced: Boolean, ms: Int = LIST): FiniteAnimationSpec<T> = if (reduced) snap() else tween(ms, easing = Exit)
}

val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun ProvideMotion(content: @Composable () -> Unit) {
    val values by LocalSyncApp.settings.values.collectAsState()
    val ctx = LocalContext.current
    val pref = values[SettingsRegistry.motion.key] ?: SettingsRegistry.motion.default
    val tick by LocalSyncApp.hub.tick.collectAsState()
    val reduced = remember(pref, tick) { Motion.reduced(ctx, pref) }
    androidx.compose.runtime.CompositionLocalProvider(LocalReducedMotion provides reduced, content = content)
}

fun Modifier.appear(): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val a = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) { if (!reduced) a.animateTo(1f, tween(Motion.LIST, easing = Motion.Enter)) }
    val dy = with(LocalDensity.current) { 8.dp.toPx() }
    graphicsLayer { alpha = a.value; translationY = (1f - a.value) * dy }
}

fun Modifier.shake(trigger: Any?): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val x = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger == null || reduced) return@LaunchedEffect
        for (v in listOf(4f, -4f, 4f, -4f, 0f)) x.animateTo(v, tween(Motion.MICRO / 2, easing = LinearEasing))
    }
    val px = LocalDensity.current.density
    graphicsLayer { translationX = x.value * px }
}

fun Modifier.pop(key: Any?): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val s = remember(key) { Animatable(if (reduced) 1f else 0.4f) }
    LaunchedEffect(key) { if (!reduced) s.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) }
    graphicsLayer { scaleX = s.value; scaleY = s.value }
}

fun Modifier.shimmer(): Modifier = composed {
    val base = MaterialTheme.colorScheme.surfaceVariant
    val hi = MaterialTheme.colorScheme.surface
    if (LocalReducedMotion.current) return@composed background(base)
    val t = rememberInfiniteTransition(label = "shimmer")
    val p by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(Motion.SHIMMER, easing = LinearEasing)), label = "shimmerX")
    drawWithContent {
        val w = size.width
        drawRect(Brush.linearGradient(listOf(base, hi, base), start = Offset(w * p - w / 2, 0f), end = Offset(w * p + w / 2, size.height)))
    }
}

@Composable
fun SkeletonList(rows: Int = 3, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(rows) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).shimmer())
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(14.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth(0.35f).height(10.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                }
            }
        }
    }
}

@Composable
fun LiveProgress(progress: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val reduced = LocalReducedMotion.current
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), if (reduced) snap() else tween(Motion.PAGE, easing = Motion.Enter), label = "progress")
    if (reduced) { LinearProgressIndicator(progress = { p }, modifier = modifier, color = color); return }
    val t = rememberInfiniteTransition(label = "flow")
    val x by t.animateFloat(0f, 1f, infiniteRepeatable(tween(Motion.SHIMMER, easing = LinearEasing), RepeatMode.Restart), label = "flowX")
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    LinearProgressIndicator(progress = { p }, color = color, modifier = modifier.drawWithContent {
        drawContent()
        val w = size.width * p
        if (w > 0f) {
            val cx = if (rtl) size.width - w * x else w * x
            val lo = if (rtl) size.width - w else 0f
            val hi = if (rtl) size.width else w
            val l = (cx - 40f).coerceIn(lo, hi)
            val r = (cx + 40f).coerceIn(lo, hi)
            if (r > l) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.45f), Color.Transparent),
                startX = cx - 40f, endX = cx + 40f), topLeft = Offset(l, 0f),
                size = androidx.compose.ui.geometry.Size(r - l, size.height))
        }
    })
}

@Composable
fun AnimatedPercent(progress: Float, style: TextStyle = MaterialTheme.typography.bodyMedium, color: Color = Color.Unspecified) {
    val reduced = LocalReducedMotion.current
    val v by androidx.compose.animation.core.animateIntAsState((progress.coerceIn(0f, 1f) * 100).toInt(),
        if (reduced) snap() else tween(Motion.PAGE), label = "pct")
    Text(androidx.compose.ui.res.stringResource(R.string.percent, v), style = style, color = color)
}

@Composable
fun PairCode(code: String, style: TextStyle, color: Color) {
    val reduced = LocalReducedMotion.current
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        code.chunked(3).forEachIndexed { i, part ->
            val a = remember(code) { Animatable(if (reduced) 1f else 0f) }
            LaunchedEffect(code) {
                if (!reduced) { kotlinx.coroutines.delay(i * Motion.MICRO.toLong()); a.animateTo(1f, tween(Motion.LIST, easing = Motion.Enter)) }
            }
            Text(part, style = style, color = color, modifier = Modifier.graphicsLayer {
                alpha = a.value; scaleX = 0.6f + 0.4f * a.value; scaleY = 0.6f + 0.4f * a.value
            })
        }
    }
}
