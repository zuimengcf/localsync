package io.localsync.app

import android.content.Context
import android.net.Uri
import io.localsync.android.KeystoreKeyProvider
import io.localsync.crypto.Bytes
import io.localsync.crypto.DeviceIdentity
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 *
 *
 *
 * ```
 * ```
 */
object Backup {
    private val MAGIC = "LSBK".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val ITERATIONS = 120_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256

    private val DB_NAMES = listOf("localsync.db", "settings.db", "localstore.db")
    private val PREFS_NAME = "localsync"
    private const val KEY_SELF_HISTORY = "selfIdentityHistory"

    data class Summary(
        val deviceId: String,
        val deviceName: String,
        val fingerprint: String,
        val peers: Int,
        val folders: Int,
        val dbs: Map<String, Long>,
        val prefs: Int,
        val createdAt: Long
    )

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    fun export(ctx: Context, hub: Hub, out: File, password: String): Summary {
        val payload = JSONObject()
        val now = System.currentTimeMillis()

        val identity = hub.node.identity
        val idObj = JSONObject()
            .put("public", identity.publicB64)
            .put("private", identity.exportPrivate())
            .put("fingerprint", identity.fingerprint)
            .put("deviceId", hub.node.deviceId)
        payload.put("identity", idObj)

        // ---- SharedPreferences ----
        val prefsObj = JSONObject()
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        for ((k, v) in sp.all) {
            when (v) {
                is String -> prefsObj.put(k, JSONObject().put("t", "s").put("v", v))
                is Boolean -> prefsObj.put(k, JSONObject().put("t", "b").put("v", v))
                is Int -> prefsObj.put(k, JSONObject().put("t", "i").put("v", v))
                is Long -> prefsObj.put(k, JSONObject().put("t", "l").put("v", v))
                is Float -> prefsObj.put(k, JSONObject().put("t", "f").put("v", v.toDouble()))
                is Set<*> -> prefsObj.put(k, JSONObject().put("t", "ss")
                    .put("v", org.json.JSONArray(v.map { it?.toString().orEmpty() })))
                else -> {  }
            }
        }
        payload.put("prefs", prefsObj)

        val dbs = JSONObject()
        val sizes = LinkedHashMap<String, Long>()
        for (name in DB_NAMES) {
            val f = ctx.getDatabasePath(name)
            if (!f.isFile) continue
            runCatching { checkpoint(ctx, name) }
            val bytes = f.readBytes()
            dbs.put(name, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            sizes[name] = bytes.size.toLong()
        }
        payload.put("dbs", dbs)

        val peersArr = org.json.JSONArray()
        for (p in hub.node.trustedPeers()) {
            peersArr.put(JSONObject()
                .put("deviceId", p.deviceId)
                .put("name", p.name)
                .put("fingerprint", p.fingerprint)
                .put("pub", p.pub)
                .put("trusted", p.trusted))
        }
        payload.put("peers", peersArr)

        val meta = JSONObject()
            .put("app", "localsync")
            .put("backupVersion", VERSION)
            .put("createdAt", now)
            .put("deviceId", hub.node.deviceId)
            .put("deviceName", hub.settings[SettingsRegistry.deviceName])
            .put("fingerprint", identity.fingerprint)
            .put("peers", hub.node.trustedPeers().size)
            .put("folders", hub.folderConfigs().size)
        payload.put("meta", meta)

        val sealed = seal(payload.toString().toByteArray(Charsets.UTF_8), password)
        out.parentFile?.mkdirs()
        out.writeBytes(sealed)

        return Summary(
            deviceId = hub.node.deviceId,
            deviceName = hub.settings[SettingsRegistry.deviceName],
            fingerprint = identity.fingerprint,
            peers = hub.node.trustedPeers().size,
            folders = hub.folderConfigs().size,
            dbs = sizes,
            prefs = prefsObj.length(),
            createdAt = now
        )
    }

    private fun checkpoint(ctx: Context, name: String) {
        val db = android.database.sqlite.SQLiteDatabase.openDatabase(
            ctx.getDatabasePath(name).absolutePath, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        )
        try {
            db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
        } finally {
            db.close()
        }
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    fun peek(file: File, password: String): JSONObject {
        val data = file.readBytes()
        return JSONObject(String(open(data, password), Charsets.UTF_8))
    }

    fun apply(ctx: Context, payload: JSONObject, oldSelfId: String? = null) {
        val dbs = payload.optJSONObject("dbs") ?: JSONObject()
        for (name in DB_NAMES) {
            val b64 = dbs.optString(name, "")
            val target = ctx.getDatabasePath(name)
            target.parentFile?.mkdirs()
            for (suffix in listOf("-wal", "-shm", "-journal")) {
                File(target.absolutePath + suffix).let { if (it.exists()) it.delete() }
            }
            if (b64.isEmpty()) {
                if (target.exists()) target.delete()
                continue
            }
            target.writeBytes(android.util.Base64.decode(b64, android.util.Base64.NO_WRAP))
        }

        val idObj = payload.optJSONObject("identity")
        if (idObj != null) {
            val pub = idObj.optString("public")
            val priv = idObj.optString("private")
            if (pub.isNotEmpty() && priv.isNotEmpty()) {
                val id = DeviceIdentity.import(priv, pub)
                val store = io.localsync.android.SqliteSyncStore(ctx)
                try {
                    val provider = KeystoreKeyProvider(store)
                    provider.save(id)
                    val expect = idObj.optString("fingerprint")
                    val actual = provider.exportFingerprint()
                    if (expect.isNotEmpty() && actual != expect) {
                        throw IllegalStateException("identity fingerprint mismatch after restore (expected $expect, got $actual)")
                    }
                } finally {
                    store.closeQuietly()
                }
            }
        }

        val prefsObj = payload.optJSONObject("prefs")
        if (prefsObj != null) {
            val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val e = sp.edit().clear()
            for (key in prefsObj.keys()) {
                val o = prefsObj.optJSONObject(key) ?: continue
                when (o.optString("t")) {
                    "s" -> e.putString(key, o.optString("v"))
                    "b" -> e.putBoolean(key, o.optBoolean("v"))
                    "i" -> e.putInt(key, o.optInt("v"))
                    "l" -> e.putLong(key, o.optLong("v"))
                    "f" -> e.putFloat(key, o.optDouble("v").toFloat())
                    "ss" -> {
                        val arr = o.optJSONArray("v") ?: org.json.JSONArray()
                        e.putStringSet(key, (0 until arr.length()).map { arr.optString(it) }.toSet())
                    }
                }
            }
            e.commit()
        }

        val newSelfFp = payload.optJSONObject("identity")?.optString("fingerprint").orEmpty()
        val newSelfPub = payload.optJSONObject("identity")?.optString("public").orEmpty()
        for (selfId in listOfNotNull(oldSelfId, newSelfFp.takeIf { it.isNotEmpty() })) {
            if (selfId.isEmpty()) continue
            runCatching {
                val store = io.localsync.android.SqliteSyncStore(ctx)
                try {
                    store.setMeta("peer|$selfId", null)
                } finally {
                    store.closeQuietly()
                }
            }
        }
        if (newSelfFp.isNotEmpty()) {
            runCatching {
                val store = io.localsync.android.SqliteSyncStore(ctx)
                try {
                    for ((k, v) in store.metaWithPrefix("peer|")) {
                        val o = runCatching { JSONObject(v) }.getOrNull() ?: continue
                        val pub = o.optString("pub")
                        val fp = runCatching { DeviceIdentity.fingerprintOf(Bytes.unb64(pub)) }.getOrNull()
                        if (fp == newSelfFp || (newSelfPub.isNotEmpty() && pub == newSelfPub)) {
                            store.setMeta(k, null)
                        }
                    }
                } finally {
                    store.closeQuietly()
                }
            }
        }

        val peersArr = payload.optJSONArray("peers")
        val selfIds = mutableSetOf<String>()
        if (peersArr != null) {
            val store = runCatching { io.localsync.android.SqliteSyncStore(ctx) }.getOrNull()
            if (store != null) {
                try {
                    for (i in 0 until peersArr.length()) {
                        val p = peersArr.optJSONObject(i) ?: continue
                        val pid = p.optString("deviceId")
                        val pfp = p.optString("fingerprint")
                        val ppub = p.optString("pub")
                        val isSelf = pid.isNotEmpty() && (pid == oldSelfId || pid == newSelfFp) ||
                                pfp.isNotEmpty() && pfp == newSelfFp ||
                                ppub.isNotEmpty() && ppub == newSelfPub
                        if (isSelf) {
                            if (pid.isNotEmpty()) selfIds += pid
                            runCatching { store.setMeta("peer|$pid", null) }
                        }
                    }
                } finally {
                    store.closeQuietly()
                }
            }
        }
        runCatching {
            val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val known = JSONObject(sp.getString("known", "{}")!!)
            val drop = known.keys().asSequence().filter { k ->
                k == oldSelfId || k == newSelfFp ||
                        (newSelfPub.isNotEmpty() && known.optJSONObject(k)?.optString("pub") == newSelfPub)
            }.toList()
            if (drop.isNotEmpty()) {
                drop.forEach { known.remove(it) }
                sp.edit().putString("known", known.toString()).commit()
            }
        }

        runCatching {
            val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = runCatching { org.json.JSONArray(sp.getString(KEY_SELF_HISTORY, "[]")!!) }
                .getOrElse { org.json.JSONArray() }
            val have = (0 until arr.length()).map { arr.optString(it) }.toMutableSet()
            listOfNotNull(oldSelfId, newSelfFp.takeIf { it.isNotEmpty() }).filter { it.isNotEmpty() }.forEach { have += it }
            selfIds.forEach { have += it }
            val out = org.json.JSONArray()
            have.forEach { out.put(it) }
            sp.edit().putString(KEY_SELF_HISTORY, out.toString()).commit()
        }
    }

    fun selfHistory(ctx: Context): Set<String> = runCatching {
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = org.json.JSONArray(sp.getString(KEY_SELF_HISTORY, "[]")!!)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }.toSet()
    }.getOrDefault(emptySet())

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    private fun key(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    private fun seal(plain: ByteArray, password: String): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS), GCMParameterSpec(TAG_BITS, iv))
        val ct = c.doFinal(plain)
        val out = java.io.ByteArrayOutputStream()
        out.write(MAGIC)
        out.write(int32(VERSION))
        out.write(int32(ITERATIONS))
        out.write(salt)
        out.write(iv)
        out.write(int32(ct.size))
        out.write(ct)
        out.write(MessageDigest.getInstance("SHA-256").digest(ct))
        return out.toByteArray()
    }

    private fun open(data: ByteArray, password: String): ByteArray {
        require(data.size > 4 + 4 + 4 + SALT_LEN + IV_LEN + 4 + 32) { "file too small" }
        require(data.copyOfRange(0, 4).contentEquals(MAGIC)) { "not a LocalSync backup" }
        var p = 4
        fun take(n: Int): ByteArray { val r = data.copyOfRange(p, p + n); p += n; return r }
        fun int(): Int {
            val b = take(4)
            return (b[0].toInt() and 0xFF shl 24) or (b[1].toInt() and 0xFF shl 16) or
                    (b[2].toInt() and 0xFF shl 8) or (b[3].toInt() and 0xFF)
        }
        val version = int()
        require(version <= VERSION) { "backup is from a newer version ($version)" }
        val iterations = int()
        val salt = take(SALT_LEN)
        val iv = take(IV_LEN)
        val len = int()
        val ct = take(len)
        val digest = take(32)
        require(MessageDigest.getInstance("SHA-256").digest(ct).contentEquals(digest)) { "backup is corrupted (checksum)" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
        try {
            return c.doFinal(ct)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw IllegalArgumentException("wrong password", e)
        }
    }

    private fun int32(v: Int) = byteArrayOf(
        (v ushr 24 and 0xFF).toByte(), (v ushr 16 and 0xFF).toByte(),
        (v ushr 8 and 0xFF).toByte(), (v and 0xFF).toByte()
    )

    fun defaultFileName(): String =
        "localsync-backup-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".lsbk"

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    fun writeTo(ctx: Context, uri: Uri, data: File) {
        ctx.contentResolver.openOutputStream(uri)?.use { o -> data.inputStream().use { it.copyTo(o) } }
            ?: throw IllegalStateException("cannot open output")
    }

    fun readFrom(ctx: Context, uri: Uri, dest: File) {
        ctx.contentResolver.openInputStream(uri)?.use { i -> dest.outputStream().use { i.copyTo(it) } }
            ?: throw IllegalStateException("cannot open input")
    }
}
