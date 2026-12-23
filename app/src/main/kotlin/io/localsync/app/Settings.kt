package io.localsync.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

enum class Layer(@StringRes val title: Int) {
    BASIC(R.string.settings_layer_basic),
    ADVANCED(R.string.settings_layer_advanced),
    DEVELOPER(R.string.settings_layer_developer)
}

abstract class Setting<T : Any>(
    val key: String,
    val layer: Layer,
    @StringRes val title: Int,
    @StringRes val desc: Int,
    val default: T
) {
    abstract fun parse(raw: String): T?
    open fun encode(v: T): String = v.toString()
    open fun validate(v: T): Int? = null
}

class BoolSetting(key: String, layer: Layer, title: Int, desc: Int, default: Boolean) :
    Setting<Boolean>(key, layer, title, desc, default) {
    override fun parse(raw: String) = raw.toBooleanStrictOrNull()
}

class IntSetting(
    key: String, layer: Layer, title: Int, desc: Int, default: Int,
    val min: Int, val max: Int,
    val presets: List<Int> = emptyList(),
    @StringRes val unit: Int = 0,
    @StringRes val zeroLabel: Int = 0
) : Setting<Int>(key, layer, title, desc, default) {
    override fun parse(raw: String) = raw.trim().toIntOrNull()
    override fun validate(v: Int) = if (v < min || v > max) R.string.err_out_of_range else null
}

class ChoiceSetting(
    key: String, layer: Layer, title: Int, desc: Int, default: String,
    val options: List<Pair<String, Int>>
) : Setting<String>(key, layer, title, desc, default) {
    override fun parse(raw: String) = raw.takeIf { r -> options.any { it.first == r } }
    override fun validate(v: String) = if (options.none { it.first == v }) R.string.err_invalid_value else null
}

class TextSetting(key: String, layer: Layer, title: Int, desc: Int, default: String = "", val maxLen: Int = 4096) :
    Setting<String>(key, layer, title, desc, default) {
    override fun parse(raw: String) = raw
    override fun validate(v: String) = if (v.length > maxLen) R.string.err_too_long else null
}

object SettingsRegistry {
    val deviceName = TextSetting("device.name", Layer.BASIC, R.string.set_device_name, R.string.set_device_name_desc, "", 64)
    val inbox = TextSetting("storage.inbox", Layer.BASIC, R.string.set_inbox, R.string.set_inbox_desc)
    val themeMode = ChoiceSetting("ui.theme_mode", Layer.BASIC, R.string.set_theme, R.string.set_theme_desc, "system",
        listOf("system" to R.string.opt_follow_system, "light" to R.string.opt_light, "dark" to R.string.opt_dark))
    val accent = IntSetting("ui.accent", Layer.BASIC, R.string.set_accent, R.string.set_accent_desc, 0, 0, Appearance.accents.size)
    val notify = BoolSetting("notify.enabled", Layer.BASIC, R.string.set_notify, R.string.set_notify_desc, true)
    val language = ChoiceSetting("ui.language", Layer.BASIC, R.string.set_language, R.string.set_language_desc, "system",
        listOf("system" to R.string.opt_follow_system, "zh-CN" to R.string.lang_zh_cn, "en" to R.string.lang_en, "ar" to R.string.lang_ar))
    val avatar = TextSetting("profile.avatar", Layer.BASIC, R.string.set_avatar, R.string.set_avatar_desc, "", 64)
    val avatarShare = BoolSetting("profile.avatar_share", Layer.BASIC, R.string.set_avatar_share, R.string.set_avatar_share_desc, true)
    val autoStart = BoolSetting("server.auto_start", Layer.BASIC, R.string.set_auto_start, R.string.set_auto_start_desc, false)
    val transferEnabled = BoolSetting("feature.transfer", Layer.BASIC, R.string.feature_transfer, R.string.feature_transfer_desc, true)
    val syncEnabled = BoolSetting("feature.sync", Layer.BASIC, R.string.feature_sync, R.string.feature_sync_desc, true)
    val shareWebEnabled = BoolSetting("feature.share_web", Layer.BASIC, R.string.feature_share_web, R.string.feature_share_web_desc, true)
    val idleTimeoutMin = IntSetting("idle.timeout_min", Layer.ADVANCED, R.string.set_idle_timeout, R.string.set_idle_timeout_desc,
        0, 0, 240, listOf(0, 5, 15, 30, 60, 120), unit = R.string.unit_minutes, zeroLabel = R.string.opt_off)
    val localSendCompat = BoolSetting("server.localsend_compat", Layer.BASIC, R.string.set_localsend_compat, R.string.set_localsend_compat_desc, true)
    val autoAcceptLocalSend = BoolSetting("transfer.auto_accept_localsend", Layer.BASIC, R.string.set_auto_accept_localsend, R.string.set_auto_accept_localsend_desc, false)
    val deviceType = ChoiceSetting("server.device_type", Layer.BASIC, R.string.set_device_type, R.string.set_device_type_desc, "mobile",
        listOf("mobile" to R.string.opt_device_mobile, "desktop" to R.string.opt_device_desktop, "web" to R.string.opt_device_web, "headless" to R.string.opt_device_headless))
    val denseLayout = BoolSetting("ui.dense_layout", Layer.BASIC, R.string.set_dense_layout, R.string.set_dense_layout_desc, false)

    val syncMinS = IntSetting("sync.interval_min_s", Layer.ADVANCED, R.string.set_sync_min, R.string.set_sync_min_desc,
        60, 15, 3600, listOf(30, 60, 120, 300), unit = R.string.unit_seconds)
    val syncMaxMin = IntSetting("sync.interval_max_min", Layer.ADVANCED, R.string.set_sync_max, R.string.set_sync_max_desc,
        30, 1, 240, listOf(10, 30, 60), unit = R.string.unit_minutes)
    val rateMb = IntSetting("transfer.rate_limit_mb", Layer.ADVANCED, R.string.set_rate, R.string.set_rate_desc,
        0, 0, 1000, listOf(0, 2, 5, 10, 20), unit = R.string.unit_mb_s, zeroLabel = R.string.opt_unlimited)
    val bgSlow = BoolSetting("transfer.bg_slow", Layer.ADVANCED, R.string.set_bg_slow, R.string.set_bg_slow_desc, true)
    val mediaEnabled = BoolSetting("media.enabled", Layer.BASIC, R.string.set_media_enabled, R.string.set_media_enabled_desc, false)
    val mediaPort = IntSetting("media.port", Layer.ADVANCED, R.string.set_media_port, R.string.set_media_port_desc,
        47321, 1024, 65535, listOf(47321, 53319, 45007, 18888))
    val mediaToken = TextSetting("media.token", Layer.BASIC, R.string.set_media_token, R.string.set_media_token_desc, "", 64)
    val mediaIdleMin = IntSetting("media.idle_min", Layer.ADVANCED, R.string.set_media_idle, R.string.set_media_idle_desc,
        30, 0, 720, listOf(0, 10, 30, 60, 120), unit = R.string.unit_minutes, zeroLabel = R.string.opt_off)
    val mediaDir = TextSetting("media.dir", Layer.BASIC, R.string.set_media_dir, R.string.set_media_dir_desc, "", 512)
    val mediaDirs = TextSetting("media.dirs", Layer.BASIC, R.string.set_media_dirs, R.string.set_media_dirs_desc, "", 4096)
    val compression = BoolSetting("transfer.compression", Layer.ADVANCED, R.string.set_compression, R.string.set_compression_desc, true)
    val confirmPolicy = ChoiceSetting("quicksend.confirm_policy", Layer.ADVANCED, R.string.set_confirm, R.string.set_confirm_desc, "ask",
        listOf("ask" to R.string.opt_confirm_ask, "auto_paired" to R.string.opt_confirm_auto_paired, "reject" to R.string.opt_confirm_reject))
    val motion = ChoiceSetting("ui.motion", Layer.ADVANCED, R.string.set_motion, R.string.set_motion_desc, "system",
        listOf("system" to R.string.opt_follow_system, "reduced" to R.string.opt_motion_reduced, "full" to R.string.opt_motion_full))
    val cardStyle = ChoiceSetting("ui.card_style", Layer.ADVANCED, R.string.set_card_style, R.string.set_card_style_desc, "outlined",
        listOf(
            "outlined" to R.string.opt_card_outlined,
            "elevated" to R.string.opt_card_elevated,
            "tonal" to R.string.opt_card_tonal,
            "accent" to R.string.opt_card_accent,
            "filled" to R.string.opt_card_filled,
            "flat" to R.string.opt_card_flat,
        ))

    val window = object : Setting<String>("transfer.window", Layer.DEVELOPER, R.string.set_window, R.string.set_window_desc, "auto") {
        override fun parse(raw: String) = raw.trim().lowercase().takeIf { it == "auto" || it.toIntOrNull() != null }
        override fun validate(v: String) =
            if (v == "auto" || (v.toIntOrNull() ?: 0) in 1..16) null else R.string.err_window
    }
    val maxConns = IntSetting("net.max_connections", Layer.DEVELOPER, R.string.set_max_conns, R.string.set_max_conns_desc,
        32, 4, 256, listOf(16, 32, 64))
    val port = IntSetting("net.port", Layer.DEVELOPER, R.string.set_port, R.string.set_port_desc,
        53318, 1, 65535, listOf(53318, 53317, 50000, 55555))
    val quotaSessionMb = IntSetting("quota.unpaired_session_mb", Layer.DEVELOPER, R.string.set_quota_session, R.string.set_quota_session_desc,
        2048, 16, 1_048_576, listOf(512, 2048, 8192), unit = R.string.unit_mb)
    val quotaFileMb = IntSetting("quota.unpaired_file_mb", Layer.DEVELOPER, R.string.set_quota_file, R.string.set_quota_file_desc,
        4096, 16, 1_048_576, listOf(1024, 4096, 16384), unit = R.string.unit_mb)
    val sessionsPerSender = IntSetting("quota.sessions_per_sender", Layer.DEVELOPER, R.string.set_sessions_sender, R.string.set_sessions_sender_desc,
        4, 1, 64, listOf(2, 4, 8))
    val maxSessions = IntSetting("quota.max_sessions", Layer.DEVELOPER, R.string.set_max_sessions, R.string.set_max_sessions_desc,
        16, 1, 256, listOf(8, 16, 32))
    val verboseLog = BoolSetting("dev.verbose_log", Layer.DEVELOPER, R.string.set_verbose, R.string.set_verbose_desc, false)

    val all: List<Setting<*>> = listOf(
        deviceName, inbox, themeMode, accent, notify, language, avatar, avatarShare, autoStart, localSendCompat,
        idleTimeoutMin, syncMinS, syncMaxMin, rateMb, bgSlow, compression, confirmPolicy, motion, cardStyle,
        autoAcceptLocalSend, deviceType, denseLayout,
        mediaEnabled, mediaPort, mediaToken, mediaIdleMin, mediaDir, mediaDirs,
        window, maxConns, port, quotaSessionMb, quotaFileMb, sessionsPerSender, maxSessions, verboseLog
    )
    val byKey: Map<String, Setting<*>> = all.associateBy { it.key }

    init {
        all.forEach { require(it.key.matches(Regex("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*"))) { "bad setting key ${it.key}" } }
        require(byKey.size == all.size) { "duplicate setting key" }
    }
}

class SettingsRepository(ctx: Context) {
    private val db = Helper(ctx.applicationContext)
    private val _values = MutableStateFlow<Map<String, String>>(emptyMap())
    val values: StateFlow<Map<String, String>> = _values

    init {
        _values.value = load()
        migrateLegacyPrefs(ctx.applicationContext)
        runCatching {
            val key = SettingsRegistry.mediaPort.key
            val cur = _values.value[key]?.trim()?.toIntOrNull()
            if (cur != null && cur in MEDIA_LEGACY_PORTS) write(key, SettingsRegistry.mediaPort.default.toString())
        }
    }

    private fun load(): Map<String, String> = runCatching {
        db.readableDatabase.rawQuery("SELECT key, value FROM settings", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
        }
    }.getOrDefault(emptyMap())

    operator fun <T : Any> get(s: Setting<T>): T = _values.value[s.key]?.let { s.parse(it) }?.takeIf { s.validate(it) == null } ?: s.default

    fun isDefault(s: Setting<*>) = !_values.value.containsKey(s.key)

    fun <T : Any> set(s: Setting<T>, v: T): Int? {
        s.validate(v)?.let { return it }
        cross(s, v)?.let { return it }
        write(s.key, s.encode(v))
        return null
    }

    fun <T : Any> setRaw(s: Setting<T>, raw: String): Int? {
        val v = s.parse(raw.trim()) ?: return R.string.err_invalid_value
        return set(s, v)
    }

    private fun cross(s: Setting<*>, v: Any): Int? {
        val r = SettingsRegistry
        return when (s) {
            r.syncMinS -> if ((v as Int) > get(r.syncMaxMin) * 60) R.string.err_sync_range else null
            r.syncMaxMin -> if ((v as Int) * 60 < get(r.syncMinS)) R.string.err_sync_range else null
            else -> null
        }
    }

    fun reset(s: Setting<*>) = delete(listOf(s.key))

    fun resetLayer(layer: Layer) = delete(SettingsRegistry.all.filter { it.layer == layer }.map { it.key })

    @Synchronized
    private fun write(key: String, value: String) {
        runCatching {
            db.writableDatabase.insertWithOnConflict("settings", null, ContentValues().apply {
                put("key", key); put("value", value); put("updated_at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        _values.value = _values.value + (key to value)
    }

    @Synchronized
    private fun delete(keys: List<String>) {
        if (keys.isEmpty()) return
        runCatching {
            val w = db.writableDatabase
            w.beginTransaction()
            try { keys.forEach { w.delete("settings", "key = ?", arrayOf(it)) }; w.setTransactionSuccessful() } finally { w.endTransaction() }
        }
        _values.value = _values.value - keys.toSet()
    }

    fun export(): JSONObject {
        val o = JSONObject().put("schema", SCHEMA_VERSION)
        SettingsRegistry.all.forEach { s ->
            @Suppress("UNCHECKED_CAST")
            val v = get(s as Setting<Any>)
            o.put(s.key, JSONObject().put("value", s.encode(v)).put("default", isDefault(s)).put("layer", s.layer.name.lowercase()))
        }
        return o
    }

    private fun migrateLegacyPrefs(ctx: Context) {
        val p = ctx.getSharedPreferences("localsync", Context.MODE_PRIVATE)
        if (p.getBoolean(MIGRATED, false)) return
        val r = SettingsRegistry
        val e = p.edit()
        p.getString("name", null)?.let { write(r.deviceName.key, it); e.remove("name") }
        p.getString("inbox", null)?.let { write(r.inbox.key, it); e.remove("inbox") }
        if (p.contains("themeMode")) {
            write(r.themeMode.key, when (p.getInt("themeMode", 0)) { Appearance.MODE_LIGHT -> "light"; Appearance.MODE_DARK -> "dark"; else -> "system" })
            e.remove("themeMode")
        }
        if (p.contains("accent")) { write(r.accent.key, p.getInt("accent", 0).toString()); e.remove("accent") }
        if (p.contains("rateMB")) { write(r.rateMb.key, p.getInt("rateMB", 0).toString()); e.remove("rateMB") }
        if (p.contains("bgSlow")) { write(r.bgSlow.key, p.getBoolean("bgSlow", true).toString()); e.remove("bgSlow") }
        e.putBoolean(MIGRATED, true).apply()
    }

    private class Helper(ctx: Context) : SQLiteOpenHelper(ctx, "settings.db", null, SCHEMA_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)
    }

    fun close() {
        runCatching { db.close() }
        _values.value = emptyMap()
    }

    companion object {
        const val SCHEMA_VERSION = 1
        private const val MIGRATED = "settingsMigrated"
        private val MEDIA_LEGACY_PORTS = setOf(8080, 8088, 8888, 8090)
    }
}
