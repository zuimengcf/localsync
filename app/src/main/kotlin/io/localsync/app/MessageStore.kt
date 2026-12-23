package io.localsync.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChatMessage(
    val id: Long,
    val msgId: String,
    val direction: Int,
    val peerId: String,
    val peerName: String,
    /** text | link | file-text */
    val type: String,
    val content: String,
    val ts: Long,
    val createdAt: Long,
    val state: Int = 1,
    val path: String? = null
) {
    val incoming get() = direction == 0
}

data class ReceivedRow(
    val id: Long, val path: String, val name: String, val size: Long,
    val fromId: String, val fromName: String, val batch: String, val createdAt: Long, val read: Boolean
)

data class TransferTask(
    val id: String, val kind: String, val peerId: String, val peerName: String,
    val payload: String,
    val state: String, val progress: Float = 0f, val retries: Int = 0, val error: String? = null,
    val nextAt: Long = 0, val msgId: String? = null,
    val createdAt: Long, val updatedAt: Long
) {
    val finished get() = state == "succeeded" || state == "failed" || state == "cancelled"

    private val json by lazy { runCatching { org.json.JSONObject(payload) }.getOrNull() }
    val group: String get() = json?.optString("group").orEmpty()
    val fileCount: Int get() = json?.optJSONArray("files")?.length() ?: 0
    val text: String get() = json?.optString("text").orEmpty()
    val files: List<java.io.File> get() = runCatching {
        json?.optJSONArray("files")?.let { a -> (0 until a.length()).map { java.io.File(a.getString(it)) } }
    }.getOrNull().orEmpty()
}

data class SentRow(
    val id: Long, val peerId: String, val peerName: String, val kind: String,
    val fileCount: Int, val bytes: Long, val result: String, val payload: String, val createdAt: Long
) {
    val files: List<java.io.File> get() = runCatching {
        org.json.JSONObject(payload).optJSONArray("files")?.let { a -> (0 until a.length()).map { java.io.File(a.getString(it)) } }
    }.getOrNull().orEmpty()
    val rel: List<String> get() = runCatching {
        org.json.JSONObject(payload).optJSONArray("rel")?.let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrNull().orEmpty()
    val text: String get() = runCatching { org.json.JSONObject(payload).optString("text") }.getOrNull().orEmpty()
}

class MessageStore(ctx: Context) : SQLiteOpenHelper(ctx, "localstore.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        createMessages(db)
        createV2(db)
        createV3(db)
    }

    private fun createV3(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS sent(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                peer_id TEXT NOT NULL, peer_name TEXT NOT NULL DEFAULT '',
                kind TEXT NOT NULL DEFAULT 'file',
                file_count INTEGER NOT NULL DEFAULT 0, bytes INTEGER NOT NULL DEFAULT 0,
                result TEXT NOT NULL,
                payload TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS sent_created ON sent(created_at)")
    }

    private fun createV2(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS received(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL,
                from_id TEXT NOT NULL, from_name TEXT NOT NULL DEFAULT '',
                batch TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL, read INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS received_created ON received(created_at)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS transfer_tasks(
                id TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                peer_id TEXT NOT NULL,
                peer_name TEXT NOT NULL DEFAULT '',
                payload TEXT NOT NULL,
                state TEXT NOT NULL,
                progress REAL NOT NULL DEFAULT 0,
                retries INTEGER NOT NULL DEFAULT 0,
                error TEXT,
                next_at INTEGER NOT NULL DEFAULT 0,
                msg_id TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )"""
        )
    }

    private fun createMessages(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                msg_id TEXT NOT NULL,
                direction INTEGER NOT NULL,
                peer_id TEXT NOT NULL,
                peer_name TEXT NOT NULL DEFAULT '',
                type TEXT NOT NULL,
                content TEXT NOT NULL,
                path TEXT,
                ts INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                state INTEGER NOT NULL DEFAULT 1,
                read INTEGER NOT NULL DEFAULT 0,
                UNIQUE(msg_id, direction, peer_id)
            )"""
        )
        db.execSQL("CREATE INDEX messages_created ON messages(created_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createV2(db)
        if (oldVersion < 3) createV3(db)
    }

    // ---------------- sent（4.12） ----------------

    fun insertSent(r: SentRow): Long = writableDatabase.insert("sent", null, ContentValues().apply {
        put("peer_id", r.peerId); put("peer_name", r.peerName); put("kind", r.kind); put("file_count", r.fileCount)
        put("bytes", r.bytes); put("result", r.result); put("payload", r.payload); put("created_at", r.createdAt)
    })

    fun sentList(limit: Int = 200): List<SentRow> =
        readableDatabase.rawQuery("SELECT id,peer_id,peer_name,kind,file_count,bytes,result,payload,created_at FROM sent ORDER BY created_at DESC, id DESC LIMIT ?",
            arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(SentRow(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4),
                    c.getLong(5), c.getString(6), c.getString(7), c.getLong(8)))
            }
        }

    fun deleteSent(id: Long) { writableDatabase.delete("sent", "id=?", arrayOf(id.toString())) }
    fun clearSent() { writableDatabase.delete("sent", null, null) }

    fun hasIncoming(peerId: String, msgId: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM messages WHERE direction=0 AND peer_id=? AND msg_id=? LIMIT 1", arrayOf(peerId, msgId)).use { it.moveToFirst() }

    fun setOutgoingState(peerId: String, msgId: String, state: Int) {
        writableDatabase.update("messages", ContentValues().apply { put("state", state) },
            "direction=1 AND peer_id=? AND msg_id=?", arrayOf(peerId, msgId))
    }

    // ---------------- received（4.8） ----------------

    fun insertReceived(r: ReceivedRow): Long = writableDatabase.insert("received", null, ContentValues().apply {
        put("path", r.path); put("name", r.name); put("size", r.size); put("from_id", r.fromId); put("from_name", r.fromName)
        put("batch", r.batch); put("created_at", r.createdAt); put("read", if (r.read) 1 else 0)
    })

    fun receivedList(limit: Int = 500): List<ReceivedRow> =
        readableDatabase.rawQuery("SELECT id,path,name,size,from_id,from_name,batch,created_at,read FROM received ORDER BY created_at DESC, id DESC LIMIT ?",
            arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(ReceivedRow(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4),
                    c.getString(5), c.getString(6), c.getLong(7), c.getInt(8) != 0))
            }
        }

    fun deleteReceived(id: Long) { writableDatabase.delete("received", "id=?", arrayOf(id.toString())) }

    fun markAllReceivedRead() {
        writableDatabase.update("received", ContentValues().apply { put("read", 1) }, "read=0", null)
    }

    fun unreadReceived(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM received WHERE read=0", null).use { c ->
        if (c.moveToFirst()) c.getInt(0) else 0
    }

    // ---------------- transfer_tasks（4.13） ----------------

    fun saveTask(t: TransferTask) {
        writableDatabase.insertWithOnConflict("transfer_tasks", null, ContentValues().apply {
            put("id", t.id); put("kind", t.kind); put("peer_id", t.peerId); put("peer_name", t.peerName)
            put("payload", t.payload); put("state", t.state); put("progress", t.progress.toDouble()); put("retries", t.retries)
            put("error", t.error); put("next_at", t.nextAt); put("msg_id", t.msgId)
            put("created_at", t.createdAt); put("updated_at", t.updatedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun tasks(limit: Int = 300): List<TransferTask> =
        readableDatabase.rawQuery("SELECT id,kind,peer_id,peer_name,payload,state,progress,retries,error,next_at,msg_id,created_at,updated_at " +
                "FROM transfer_tasks ORDER BY created_at DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(TransferTask(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getString(5), c.getFloat(6), c.getInt(7), if (c.isNull(8)) null else c.getString(8), c.getLong(9),
                    if (c.isNull(10)) null else c.getString(10), c.getLong(11), c.getLong(12)))
            }
        }

    fun deleteTask(id: String) { writableDatabase.delete("transfer_tasks", "id=?", arrayOf(id)) }

    fun clearFinishedTasks(olderThan: Long = Long.MAX_VALUE) {
        writableDatabase.delete("transfer_tasks", "state IN ('succeeded','failed','cancelled') AND updated_at < ?", arrayOf(olderThan.toString()))
    }

    fun insert(m: ChatMessage): Long = writableDatabase.insertWithOnConflict("messages", null, ContentValues().apply {
        put("msg_id", m.msgId); put("direction", m.direction); put("peer_id", m.peerId); put("peer_name", m.peerName)
        put("type", m.type); put("content", m.content); put("path", m.path); put("ts", m.ts)
        put("created_at", m.createdAt); put("state", m.state)
    }, SQLiteDatabase.CONFLICT_IGNORE)

    fun setState(id: Long, state: Int) {
        writableDatabase.update("messages", ContentValues().apply { put("state", state) }, "id=?", arrayOf(id.toString()))
    }

    fun delete(id: Long) { writableDatabase.delete("messages", "id=?", arrayOf(id.toString())) }

    fun recent(limit: Int = 200): List<ChatMessage> =
        readableDatabase.rawQuery(
            "SELECT id,msg_id,direction,peer_id,peer_name,type,content,ts,created_at,state,path FROM messages ORDER BY ts DESC, msg_id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    ChatMessage(c.getLong(0), c.getString(1), c.getInt(2), c.getString(3), c.getString(4), c.getString(5),
                        c.getString(6), c.getLong(7), c.getLong(8), c.getInt(9), if (c.isNull(10)) null else c.getString(10))
                )
            }
        }

    fun prune(keepMs: Long = 90L * 24 * 3600 * 1000) {
        val cut = (System.currentTimeMillis() - keepMs).toString()
        writableDatabase.delete("messages", "created_at < ?", arrayOf(cut))
        writableDatabase.delete("received", "created_at < ?", arrayOf(cut))
        writableDatabase.delete("sent", "created_at < ?", arrayOf(cut))
        clearFinishedTasks(System.currentTimeMillis() - 7L * 24 * 3600 * 1000)
    }
}
