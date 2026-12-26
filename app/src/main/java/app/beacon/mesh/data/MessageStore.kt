package app.beacon.mesh.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.beacon.mesh.net.Alert
import app.beacon.mesh.net.AlertKind
import app.beacon.mesh.net.GeoFix
import app.beacon.mesh.net.Packet
import app.beacon.mesh.net.VoicePart

data class ChatMessage(
    val id: Long,
    val sender: Long,
    val name: String,
    val text: String,
    val time: Long,
    val ttl: Int,
    val mine: Boolean,
    /** For our own messages: at least one other phone has it. */
    val handedOver: Boolean,
) {
    val relays: Int get() = Packet.MAX_TTL - ttl
}

enum class Delivery { WAITING, SENT, DELIVERED }

data class DirectMessage(
    val id: Long,
    /** The other person, whoever wrote it. */
    val peer: Long,
    val text: String,
    val time: Long,
    val mine: Boolean,
    val delivery: Delivery = Delivery.DELIVERED,
    /** Above zero for a voice note, whose sound is in its own file. */
    val voiceMs: Int = 0,
    /** Our own voice note: the packets it was sent as. */
    val parts: List<Long> = emptyList(),
)

/** Someone we have a private chat with, and the keys that chat is tied to. */
class Contact(
    val id: Long,
    val signKey: ByteArray,
    val boxKey: ByteArray,
    /** When the person announced [boxKey] and [name], by their clock. */
    val updated: Long,
    val name: String,
    val verified: Boolean = false,
    val unread: Int = 0,
) {
    fun with(
        boxKey: ByteArray = this.boxKey, updated: Long = this.updated, name: String = this.name,
        verified: Boolean = this.verified, unread: Int = this.unread,
    ) = Contact(id, signKey, boxKey, updated, name, verified, unread)
}

/** [legacyId] is the random id used before 0.3; [selfId] is the key-based one that replaces it. */
class MessageStore(context: Context, private val legacyId: Long, private val selfId: Long) :
    SQLiteOpenHelper(context, "beacon.db", null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE messages(
            id INTEGER PRIMARY KEY, sender INTEGER NOT NULL, name TEXT NOT NULL, text TEXT NOT NULL,
            time INTEGER NOT NULL, ttl INTEGER NOT NULL, mine INTEGER NOT NULL, handed_over INTEGER NOT NULL)"""
        )
        createAlerts(db)
        createDirect(db)
        addVoice(db)
    }

    /** One row per person: only their latest status matters. */
    private fun createAlerts(db: SQLiteDatabase) = db.execSQL(
        """CREATE TABLE alerts(
            sender INTEGER PRIMARY KEY, name TEXT NOT NULL, kind INTEGER NOT NULL,
            since INTEGER NOT NULL, time INTEGER NOT NULL, note TEXT NOT NULL, ttl INTEGER NOT NULL,
            latitude REAL, longitude REAL, accuracy REAL, fix_time INTEGER)"""
    )

    private fun createDirect(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE contacts(
            id INTEGER PRIMARY KEY, sign_key BLOB NOT NULL, box_key BLOB NOT NULL, updated INTEGER NOT NULL,
            name TEXT NOT NULL, verified INTEGER NOT NULL, unread INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE direct(
            id INTEGER PRIMARY KEY, peer INTEGER NOT NULL, text TEXT NOT NULL, time INTEGER NOT NULL,
            mine INTEGER NOT NULL, delivery INTEGER NOT NULL)"""
        )
        // Signed packets, exactly as received, to hand to phones that come into range later.
        db.execSQL("CREATE TABLE carried(id INTEGER PRIMARY KEY, packet BLOB NOT NULL)")
        // Private messages already handled, so a late copy can't bring back a deleted chat.
        db.execSQL("CREATE TABLE handled(id INTEGER PRIMARY KEY)")
    }

    private fun addVoice(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE direct ADD COLUMN voice_ms INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE direct ADD COLUMN parts TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE handled ADD COLUMN time INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """CREATE TABLE voice_parts(
            peer INTEGER NOT NULL, note INTEGER NOT NULL, part INTEGER NOT NULL, time INTEGER NOT NULL,
            data BLOB NOT NULL, PRIMARY KEY(peer, note, part))"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            if (oldVersion == 2) db.execSQL("ALTER TABLE alerts RENAME TO alerts_old")
            createAlerts(db)
            createDirect(db)
            if (oldVersion == 2) {
                // Other people's old ids no longer exist, so nobody could ever end those alerts.
                val columns = "name, kind, since, time, note, ttl, latitude, longitude, accuracy, fix_time"
                db.execSQL(
                    "INSERT INTO alerts(sender, $columns) SELECT ?, $columns FROM alerts_old WHERE sender = ?",
                    arrayOf<Any>(selfId, legacyId),
                )
                db.execSQL("DROP TABLE alerts_old")
            }
        }
        if (oldVersion < 4) addVoice(db)
    }

    fun save(message: ChatMessage) = put("messages") {
        put("id", message.id)
        put("sender", message.sender)
        put("name", message.name)
        put("text", message.text)
        put("time", message.time)
        put("ttl", message.ttl)
        put("mine", message.mine)
        put("handed_over", message.handedOver)
    }

    fun deleteMessage(id: Long) = delete("messages", "id", id)

    fun save(alert: Alert) = put("alerts") {
        put("sender", alert.sender)
        put("name", alert.name)
        put("kind", alert.kind.code)
        put("since", alert.since)
        put("time", alert.time)
        put("note", alert.note)
        put("ttl", alert.ttl)
        put("latitude", alert.fix?.latitude)
        put("longitude", alert.fix?.longitude)
        put("accuracy", alert.fix?.accuracy)
        put("fix_time", alert.fix?.time)
    }

    fun save(contact: Contact) = put("contacts") {
        put("id", contact.id)
        put("sign_key", contact.signKey)
        put("box_key", contact.boxKey)
        put("updated", contact.updated)
        put("name", contact.name)
        put("verified", contact.verified)
        put("unread", contact.unread)
    }

    fun save(message: DirectMessage) = put("direct") {
        put("id", message.id)
        put("peer", message.peer)
        put("text", message.text)
        put("time", message.time)
        put("mine", message.mine)
        put("delivery", message.delivery.ordinal)
        put("voice_ms", message.voiceMs)
        put("parts", message.parts.joinToString(","))
    }

    fun deleteChat(peer: Long) {
        delete("direct", "peer", peer)
        delete("contacts", "id", peer)
        delete("voice_parts", "peer", peer)
    }

    fun carry(packet: Packet) = put("carried") {
        put("id", packet.id)
        put("packet", packet.encode())
    }

    fun drop(packetId: Long) = delete("carried", "id", packetId)
    fun markHandled(id: Long) = put("handled") {
        put("id", id)
        put("time", System.currentTimeMillis())
    }

    fun handledSince(time: Long, limit: Int): List<Long> =
        read("handled", where = "time > $time", newest = limit) { it.getLong(0) }

    /** Keeps one part, unless this person already has too many unfinished notes waiting here. */
    fun savePart(peer: Long, part: VoicePart, limit: Int) {
        if (read("voice_parts", where = "peer = $peer") { true }.size >= limit) return
        put("voice_parts") {
            put("peer", peer)
            put("note", part.noteId)
            put("part", part.index)
            put("time", System.currentTimeMillis())
            put("data", part.data)
        }
    }

    /** The whole recording, once every part is here. */
    fun assemble(peer: Long, note: Long, count: Int): ByteArray? {
        val parts = read("voice_parts", where = "peer = $peer AND note = $note") { it.getInt(2) to it.getBlob(4) }
        if (parts.size != count) return null
        writableDatabase.delete("voice_parts", "peer = $peer AND note = $note", null)
        return parts.sortedBy { it.first }.map { it.second }.reduce(ByteArray::plus)
    }

    fun dropPartsBefore(time: Long) {
        writableDatabase.delete("voice_parts", "time < $time", null)
    }
    fun wasHandled(id: Long) = read("handled", where = "id = $id") { true }.isNotEmpty()

    /** Newest [limit] messages, oldest first. */
    fun recent(limit: Int) = read("messages", newest = limit) { c ->
        ChatMessage(
            id = c.getLong(0), sender = c.getLong(1), name = c.getString(2), text = c.getString(3),
            time = c.getLong(4), ttl = c.getInt(5), mine = c.getInt(6) == 1, handedOver = c.getInt(7) == 1,
        )
    }.asReversed()

    fun recentDirect(limit: Int) = read("direct", newest = limit) { c ->
        DirectMessage(
            id = c.getLong(0), peer = c.getLong(1), text = c.getString(2), time = c.getLong(3),
            mine = c.getInt(4) == 1, delivery = Delivery.entries[c.getInt(5)], voiceMs = c.getInt(6),
            parts = c.getString(7).split(',').mapNotNull { it.toLongOrNull() },
        )
    }.asReversed()

    fun alerts() = read("alerts") { c ->
        val fix = if (c.isNull(7)) null else GeoFix(c.getDouble(7), c.getDouble(8), c.getFloat(9), c.getLong(10))
        AlertKind.of(c.getInt(2))?.let { kind ->
            Alert(
                sender = c.getLong(0), name = c.getString(1), kind = kind, since = c.getLong(3),
                time = c.getLong(4), fix = fix, note = c.getString(5), ttl = c.getInt(6),
            )
        }
    }

    fun contacts() = read("contacts") { c ->
        Contact(
            id = c.getLong(0), signKey = c.getBlob(1), boxKey = c.getBlob(2), updated = c.getLong(3),
            name = c.getString(4), verified = c.getInt(5) == 1, unread = c.getInt(6),
        )
    }

    fun carried() = read("carried") { Packet.decode(it.getBlob(1)) }

    private inline fun put(table: String, fill: ContentValues.() -> Unit) {
        writableDatabase.insertWithOnConflict(table, null, ContentValues().apply(fill), SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun delete(table: String, column: String, value: Long) {
        writableDatabase.delete(table, "$column = $value", null)
    }

    private inline fun <T : Any> read(
        table: String, where: String? = null, newest: Int? = null, row: (Cursor) -> T?,
    ): List<T> =
        readableDatabase.query(
            table, null, where, null, null, null, newest?.let { "time DESC" }, newest?.toString(),
        ).use { c -> buildList { while (c.moveToNext()) row(c)?.let(::add) } }
}
