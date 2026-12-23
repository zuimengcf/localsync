package io.localsync.desktop

import io.localsync.core.Json
import io.localsync.core.OpType
import io.localsync.core.PeerAck
import io.localsync.core.RecordState
import io.localsync.core.StateDigest
import io.localsync.core.SyncOp
import io.localsync.core.SyncStore
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class JdbcSyncStore(file: File) : SyncStore {
    private val conn: Connection
    private val lock = ReentrantLock()
    private var depth = 0

    init {
        Class.forName("org.sqlite.JDBC")
        file.absoluteFile.parentFile?.mkdirs()
        conn = DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath)
        conn.createStatement().use { s ->
            s.execute("PRAGMA journal_mode=WAL")
            s.execute("PRAGMA synchronous=NORMAL")
            s.execute("PRAGMA busy_timeout=5000")
            val v = s.executeQuery("PRAGMA user_version").use { if (it.next()) it.getInt(1) else 0 }
            if (v < 1) {
                s.execute("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY NOT NULL, v TEXT)")
                s.execute("CREATE TABLE IF NOT EXISTS vv(origin TEXT PRIMARY KEY NOT NULL, seq INTEGER NOT NULL)")
                s.execute(
                    """CREATE TABLE IF NOT EXISTS state(
                        coll TEXT NOT NULL, k TEXT NOT NULL,
                        hash TEXT NOT NULL, alive INTEGER NOT NULL, shadow INTEGER NOT NULL,
                        vals TEXT NOT NULL, clocks TEXT NOT NULL, born TEXT, deleted TEXT, token TEXT,
                        PRIMARY KEY(coll, k))"""
                )
                s.execute("CREATE INDEX IF NOT EXISTS idx_state_dead ON state(alive)")
                s.execute("CREATE INDEX IF NOT EXISTS idx_state_shadow ON state(coll, shadow)")
                s.execute("CREATE TABLE IF NOT EXISTS acks(peer TEXT PRIMARY KEY NOT NULL, vv TEXT NOT NULL, at INTEGER NOT NULL)")
                s.execute(
                    """CREATE TABLE IF NOT EXISTS ops(
                        origin TEXT NOT NULL, seq INTEGER NOT NULL,
                        coll TEXT NOT NULL, k TEXT NOT NULL, hlc TEXT NOT NULL,
                        type INTEGER NOT NULL, isCreate INTEGER NOT NULL, units TEXT,
                        PRIMARY KEY(origin, seq))"""
                )
                s.execute("CREATE INDEX IF NOT EXISTS idx_ops_key ON ops(coll, k)")
                s.execute("PRAGMA user_version=1")
            }
        }
    }

    fun close() = lock.withLock { runCatching { conn.close() } }

    override fun <T> transaction(block: () -> T): T = lock.withLock {
        if (depth == 0) conn.autoCommit = false
        depth++
        var ok = false
        try {
            val r = block()
            ok = true
            r
        } finally {
            depth--
            if (depth == 0) {
                try {
                    if (ok) conn.commit() else conn.rollback()
                } finally {
                    conn.autoCommit = true
                }
            }
        }
    }

    private inline fun <T> q(sql: String, vararg args: Any?, body: (ResultSet) -> T): T = lock.withLock {
        conn.prepareStatement(sql).use { st -> bind(st, args); st.executeQuery().use(body) }
    }

    private fun exec(sql: String, vararg args: Any?): Int = lock.withLock {
        conn.prepareStatement(sql).use { st -> bind(st, args); st.executeUpdate() }
    }

    private fun bind(st: PreparedStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            when (a) {
                null -> st.setNull(i + 1, java.sql.Types.NULL)
                is String -> st.setString(i + 1, a)
                is Long -> st.setLong(i + 1, a)
                is Int -> st.setInt(i + 1, a)
                is Boolean -> st.setInt(i + 1, if (a) 1 else 0)
                else -> st.setString(i + 1, a.toString())
            }
        }
    }

    override fun getMeta(key: String): String? = q("SELECT v FROM meta WHERE k=?", key) { if (it.next()) it.getString(1) else null }

    override fun setMeta(key: String, value: String?) {
        if (value == null) exec("DELETE FROM meta WHERE k=?", key)
        else exec("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)", key, value)
    }

    override fun metaWithPrefix(prefix: String): Map<String, String> =
        q("SELECT k, v FROM meta WHERE k >= ? AND k < ?", prefix, prefix + "\uffff") {
            val m = HashMap<String, String>()
            while (it.next()) m[it.getString(1)] = it.getString(2)
            m
        }

    override fun versionVector(): Map<String, Long> = q("SELECT origin, seq FROM vv") {
        val m = HashMap<String, Long>()
        while (it.next()) m[it.getString(1)] = it.getLong(2)
        m
    }

    override fun setVersion(origin: String, seq: Long) {
        exec("INSERT OR REPLACE INTO vv(origin, seq) VALUES(?, ?)", origin, seq)
    }

    override fun setPeerAck(peer: String, vv: Map<String, Long>, at: Long) {
        exec("INSERT OR REPLACE INTO acks(peer, vv, at) VALUES(?, ?, ?)", peer, gson.toJson(vv), at)
    }

    override fun peerAcks(): Map<String, PeerAck> = q("SELECT peer, vv, at FROM acks") {
        val m = HashMap<String, PeerAck>()
        while (it.next()) {
            val vv = com.google.gson.JsonParser.parseString(it.getString(2)).asJsonObject
                .entrySet().associate { e -> e.key to e.value.asLong }
            m[it.getString(1)] = PeerAck(vv, it.getLong(3))
        }
        m
    }

    override fun removePeerAck(peer: String) { exec("DELETE FROM acks WHERE peer=?", peer) }

    override fun getState(collection: String, key: String): RecordState? =
        q("SELECT vals, clocks, born, deleted, shadow FROM state WHERE coll=? AND k=?", collection, key) {
            if (!it.next()) null
            else RecordState(
                collection, key,
                Json.unitsFromJson(it.getString(1)),
                Json.clocksFromJson(it.getString(2)),
                it.getString(3), it.getString(4), it.getInt(5) != 0
            )
        }

    override fun putState(state: RecordState, alive: Boolean, token: String?) {
        exec(
            "INSERT OR REPLACE INTO state(coll, k, hash, alive, shadow, vals, clocks, born, deleted, token) VALUES(?,?,?,?,?,?,?,?,?,?)",
            state.collection, state.key, state.hash(), alive, state.shadow,
            Json.unitsToJson(state.values) ?: "{}", Json.clocksToJson(state.clocks), state.born, state.deleted, token
        )
    }

    override fun removeState(collection: String, key: String) { exec("DELETE FROM state WHERE coll=? AND k=?", collection, key) }

    override fun stateDigests(collection: String): Map<String, StateDigest> =
        q("SELECT k, hash, alive, shadow, token FROM state WHERE coll=?", collection) {
            val m = HashMap<String, StateDigest>()
            while (it.next()) m[it.getString(1)] = StateDigest(it.getString(2), it.getInt(3) != 0, it.getInt(4) != 0, it.getString(5))
            m
        }

    override fun shadowKeys(collection: String): List<String> =
        q("SELECT k FROM state WHERE coll=? AND shadow=1", collection) {
            val l = ArrayList<String>()
            while (it.next()) l += it.getString(1)
            l
        }

    override fun tombstones(): List<Pair<String, String>> =
        q("SELECT coll, k FROM state WHERE alive=0 AND shadow=0 AND deleted IS NOT NULL") {
            val l = ArrayList<Pair<String, String>>()
            while (it.next()) l += it.getString(1) to it.getString(2)
            l
        }

    override fun appendOp(op: SyncOp) {
        exec(
            "INSERT OR IGNORE INTO ops(origin, seq, coll, k, hlc, type, isCreate, units) VALUES(?,?,?,?,?,?,?,?)",
            op.origin, op.seq, op.collection, op.key, op.hlc, op.type.ordinal, op.create, Json.unitsToJson(op.units)
        )
    }

    override fun hasOp(origin: String, seq: Long): Boolean = q("SELECT 1 FROM ops WHERE origin=? AND seq=?", origin, seq) { it.next() }

    override fun opsForKey(collection: String, key: String): List<SyncOp> =
        queryOps("SELECT $OP_COLS FROM ops WHERE coll=? AND k=?", collection, key)

    override fun deleteOp(origin: String, seq: Long) { exec("DELETE FROM ops WHERE origin=? AND seq=?", origin, seq) }

    override fun opsAfter(vv: Map<String, Long>, limit: Int): List<SyncOp> {
        if (vv.isEmpty()) return queryOps("SELECT $OP_COLS FROM ops ORDER BY origin, seq LIMIT $limit")
        val args = ArrayList<Any?>()
        val sb = StringBuilder("SELECT $OP_COLS FROM ops WHERE seq > CASE origin ")
        vv.forEach { (o, s) -> sb.append("WHEN ? THEN ? "); args += o; args += s }
        sb.append("ELSE 0 END ORDER BY origin, seq LIMIT ").append(limit)
        return queryOps(sb.toString(), *args.toTypedArray())
    }

    override fun opCount(): Long = q("SELECT COUNT(*) FROM ops") { if (it.next()) it.getLong(1) else 0L }

    private fun queryOps(sql: String, vararg args: Any?): List<SyncOp> = q(sql, *args) {
        val l = ArrayList<SyncOp>()
        while (it.next()) {
            val units = it.getString(8)
            l += SyncOp(
                origin = it.getString(1), seq = it.getLong(2), collection = it.getString(3), key = it.getString(4),
                hlc = it.getString(5), type = OpType.entries[it.getInt(6)], create = it.getInt(7) != 0,
                units = if (units == null) null else Json.unitsFromJson(units)
            )
        }
        l
    }

    companion object {
        private val gson = com.google.gson.Gson()
        private const val OP_COLS = "origin, seq, coll, k, hlc, type, isCreate, units"
    }
}
