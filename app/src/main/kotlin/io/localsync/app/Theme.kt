package io.localsync.app

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

data class Accent(@StringRes val name: Int, val light: Color, val dark: Color, val lightContainer: Color, val darkContainer: Color)

object Appearance {
    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    fun modeOf(id: String) = when (id) { "light" -> MODE_LIGHT; "dark" -> MODE_DARK; else -> MODE_SYSTEM }

    val Brand = Accent(R.string.accent_brand, Color(0xFF2D6CDF), Color(0xFF9EBEF5), Color(0xFFD8E4FB), Color(0xFF173E85))

    val accents = listOf(
        Brand,
        Accent(R.string.accent_teal, Color(0xFF00796B), Color(0xFF80CBC4), Color(0xFFB2DFDB), Color(0xFF004D45)),
        Accent(R.string.accent_purple, Color(0xFF6750A4), Color(0xFFD0BCFF), Color(0xFFEADDFF), Color(0xFF4F378B)),
        Accent(R.string.accent_green, Color(0xFF2E7D32), Color(0xFFA5D6A7), Color(0xFFC8E6C9), Color(0xFF1B5E20)),
        Accent(R.string.accent_orange, Color(0xFFB35000), Color(0xFFFFB77C), Color(0xFFFFDCC2), Color(0xFF7A3500)),
        Accent(R.string.accent_pink, Color(0xFFB0275F), Color(0xFFFFB0C9), Color(0xFFFFD9E2), Color(0xFF7D1240)),
    )

    val OnDark = Color(0xFF1A1C1B)
    private val OnContainerLight = Color(0xFF1A1C1B)
    private val OnContainerDark = Color(0xFFF2F2F2)

    fun scheme(dark: Boolean, a: Accent): ColorScheme =
        if (dark) darkColorScheme(
            primary = a.dark, onPrimary = OnDark,
            primaryContainer = a.darkContainer, onPrimaryContainer = OnContainerDark,
            secondary = a.dark, onSecondary = OnDark,
            secondaryContainer = a.darkContainer, onSecondaryContainer = OnContainerDark,
            tertiary = a.dark, onTertiary = OnDark,
        ) else lightColorScheme(
            primary = a.light, onPrimary = Color.White,
            primaryContainer = a.lightContainer, onPrimaryContainer = OnContainerLight,
            secondary = a.light, onSecondary = Color.White,
            secondaryContainer = a.lightContainer, onSecondaryContainer = OnContainerLight,
            tertiary = a.light, onTertiary = Color.White,
        )

    fun fallback(dark: Boolean) = scheme(dark, Brand)
}

@Immutable
data class StatusColors(
    val success: Color, val onSuccess: Color,
    val progress: Color, val onProgress: Color,
    val error: Color, val onError: Color,
    val conflict: Color, val onConflict: Color,
    val offline: Color,
) {
    companion object {
        val Light = StatusColors(
            success = Color(0xFF2E7D32), onSuccess = Color.White,
            progress = Color(0xFF1565C0), onProgress = Color.White,
            error = Color(0xFFC62828), onError = Color.White,
            conflict = Color(0xFF9A5B00), onConflict = Color.White,
            offline = Color(0xFF707070),
        )
        val Dark = StatusColors(
            success = Color(0xFF66BB6A), onSuccess = Appearance.OnDark,
            progress = Color(0xFF64B5F6), onProgress = Appearance.OnDark,
            error = Color(0xFFEF5350), onError = Appearance.OnDark,
            conflict = Color(0xFFFFC107), onConflict = Appearance.OnDark,
            offline = Color(0xFF9E9E9E),
        )
    }
}

val LocalStatusColors = staticCompositionLocalOf { StatusColors.Light }

@Composable
@ReadOnlyComposable
fun statusColors(): StatusColors = LocalStatusColors.current

@Composable
fun LocalSyncTheme(content: @Composable () -> Unit) {
    val values by LocalSyncApp.settings.values.collectAsState()
    val mode = Appearance.modeOf(values[SettingsRegistry.themeMode.key] ?: "system")
    val accent = values[SettingsRegistry.accent.key]?.toIntOrNull() ?: 0
    val dense = values[SettingsRegistry.denseLayout.key]?.toBooleanStrictOrNull() ?: SettingsRegistry.denseLayout.default
    val dark = when (mode) {
        Appearance.MODE_LIGHT -> false
        Appearance.MODE_DARK -> true
        else -> isSystemInDarkTheme()
    }
    val ctx = LocalContext.current
    val preset = Appearance.accents.getOrNull(accent - 1)
    val scheme = when {
        preset != null -> Appearance.scheme(dark, preset)
        Build.VERSION.SDK_INT >= 31 -> runCatching {
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }.getOrElse { Appearance.fallback(dark) }
        else -> Appearance.fallback(dark)
    }
    val base = LocalDensity.current
    val scaled = if (dense) Density(base.density * 0.85f, base.fontScale * 0.9f) else base
    CompositionLocalProvider(
        LocalStatusColors provides if (dark) StatusColors.Dark else StatusColors.Light,
        LocalDensity provides scaled,
    ) {
        MaterialTheme(colorScheme = scheme) { ProvideMotion(content) }
    }
}

enum class CardStyle { OUTLINED, ELEVATED, TONAL, ACCENT, FILLED, FLAT }

fun cardStyleOf(id: String): CardStyle = when (id) {
    "elevated" -> CardStyle.ELEVATED
    "tonal" -> CardStyle.TONAL
    "accent" -> CardStyle.ACCENT
    "filled" -> CardStyle.FILLED
    "flat" -> CardStyle.FLAT
    else -> CardStyle.OUTLINED
}

@Composable
fun StyleCard(style: CardStyle, modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    when (style) {
        CardStyle.OUTLINED -> androidx.compose.material3.OutlinedCard(modifier, content = content)
        CardStyle.ELEVATED -> androidx.compose.material3.ElevatedCard(modifier, content = content)
        CardStyle.TONAL -> androidx.compose.material3.Card(
            modifier = modifier,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = cs.secondaryContainer),
            content = content,
        )
        CardStyle.ACCENT -> androidx.compose.material3.OutlinedCard(
            modifier = modifier,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = androidx.compose.material3.CardDefaults.outlinedCardColors(containerColor = cs.primaryContainer),
            border = androidx.compose.foundation.BorderStroke(1.5.dp, cs.primary),
            content = content,
        )
        CardStyle.FILLED -> androidx.compose.material3.Card(
            modifier = modifier,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = cs.surfaceVariant),
            content = content,
        )
        CardStyle.FLAT -> androidx.compose.foundation.layout.Column(modifier, content = content)
    }
}
