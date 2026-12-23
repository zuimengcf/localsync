package io.localsync.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale

object Lang {
    fun current(ctx: Context): String = runCatching { LocalSyncApp.settings[SettingsRegistry.language] }.getOrDefault("system")

    fun locale(tag: String): Locale? = when (tag) {
        "system" -> null
        else -> Locale.forLanguageTag(tag)
    }

    @Suppress("DEPRECATION")
    private val systemLocale: Locale by lazy {
        if (Build.VERSION.SDK_INT >= 24) Resources.getSystem().configuration.locales[0] else Resources.getSystem().configuration.locale
    }

    fun configure(conf: Configuration, loc: Locale) {
        conf.setLocale(loc)
        if (Build.VERSION.SDK_INT >= 24) conf.setLocales(LocaleList(loc))
    }

    fun wrap(base: Context): Context {
        val loc = locale(current(base)) ?: return base
        Locale.setDefault(loc)
        val conf = Configuration(base.resources.configuration)
        configure(conf, loc)
        return base.createConfigurationContext(conf)
    }

    fun apply(act: Activity, tag: String) {
        LocalSyncApp.settings.set(SettingsRegistry.language, tag)
        Locale.setDefault(locale(tag) ?: systemLocale)
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            act.getSystemService(android.app.LocaleManager::class.java).applicationLocales =
                if (tag == "system") LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        }
        S.invalidate()
        Notifier.relabelChannels(act.applicationContext)
        act.recreate()
    }
}

object S {
    @Volatile private var cached: Pair<String, Resources>? = null

    fun res(): Resources {
        val app = LocalSyncApp.instance
        val tag = Lang.current(app)
        cached?.let { if (it.first == tag) return it.second }
        val r = Lang.locale(tag)?.let { loc ->
            val conf = Configuration(app.resources.configuration).apply { Lang.configure(this, loc) }
            app.createConfigurationContext(conf).resources
        } ?: app.resources
        cached = tag to r
        return r
    }

    fun invalidate() { cached = null }

    operator fun invoke(@StringRes id: Int, vararg args: Any): String = res().getString(id, *args)
    fun plural(@PluralsRes id: Int, n: Int, vararg args: Any): String = res().getQuantityString(id, n, *args)
}

object Fmt {
    private fun num(v: Double, digits: Int): String = java.text.NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        maximumFractionDigits = digits; minimumFractionDigits = digits
    }.format(v)

    fun size(b: Long): String = when {
        b >= 1L shl 30 -> S(R.string.size_gb, num(b / (1L shl 30).toDouble(), 1))
        b >= 1L shl 20 -> S(R.string.size_mb, num(b / (1L shl 20).toDouble(), 1))
        b >= 1L shl 10 -> S(R.string.size_kb, num(b / 1024.0, if (b < 10 * 1024) 1 else 0))
        else -> S.plural(R.plurals.size_bytes, b.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), b.toInt())
    }

    fun rate(bps: Double): String = S(R.string.rate_per_second, size(bps.toLong()))

    fun eta(ms: Long): String {
        val s = ((ms + 999) / 1000).toInt()
        return when {
            s < 60 -> S.plural(R.plurals.eta_seconds, s, s)
            s < 3600 -> S(R.string.eta_min_sec, S.plural(R.plurals.minutes, s / 60, s / 60), S.plural(R.plurals.seconds, s % 60, s % 60))
            else -> S(R.string.eta_hour_min, S.plural(R.plurals.hours, s / 3600, s / 3600), S.plural(R.plurals.minutes, s % 3600 / 60, s % 3600 / 60))
        }
    }

    fun clock(t: Long, now: Long = System.currentTimeMillis()): String {
        val d = now - t
        if (d in 0 until 60_000) return S(R.string.time_just_now)
        if (d in 60_000 until 3_600_000) return S.plural(R.plurals.time_minutes_ago, (d / 60_000).toInt(), (d / 60_000).toInt())
        val loc = Locale.getDefault()
        val day = java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT)
        val same = day.format(java.util.Date(t)) == day.format(java.util.Date(now))
        val skeleton = if (same) "Hm" else "MMMdHm"
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, skeleton)
        return java.text.SimpleDateFormat(pattern, loc).format(java.util.Date(t))
    }

    fun time(t: Long = System.currentTimeMillis()): String {
        val loc = Locale.getDefault()
        return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(loc, "Hms"), loc).format(java.util.Date(t))
    }

    fun interval(ms: Long): String =
        if (ms < 60_000) S.plural(R.plurals.seconds, (ms / 1000).toInt(), (ms / 1000).toInt())
        else S.plural(R.plurals.minutes, (ms / 60_000).toInt(), (ms / 60_000).toInt())
}

fun human(b: Long): String = Fmt.size(b)
fun clock(t: Long): String = Fmt.clock(t)
