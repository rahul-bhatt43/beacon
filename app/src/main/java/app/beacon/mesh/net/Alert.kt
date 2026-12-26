package app.beacon.mesh.net

/** [urgent] kinds are repeated until the person ends them; the others end an SOS or stand alone. */
enum class AlertKind(val code: Int, val urgent: Boolean) {
    MEDICAL(1, true), TRAPPED(2, true), DANGER(3, true), SAFE(4, false), CANCELLED(5, false);

    companion object {
        fun of(code: Int?) = entries.firstOrNull { it.code == code }
    }
}

data class GeoFix(val latitude: Double, val longitude: Double, val accuracy: Float, val time: Long)

/** Someone's latest emergency status. A newer one from the same person replaces it. */
data class Alert(
    val sender: Long,
    val name: String,
    val kind: AlertKind,
    /** When this SOS began. Stays the same while it repeats. */
    val since: Long,
    /** When this copy was sent, by the sender's clock. */
    val time: Long,
    val fix: GeoFix? = null,
    val note: String = "",
    val ttl: Int = Packet.MAX_TTL,
) {
    val urgent get() = kind.urgent

    fun toPacket(from: Identity): Packet {
        val place = fix?.let { "${it.latitude};${it.longitude};${it.accuracy};${it.time}" }.orEmpty()
        val text = "${kind.code}\n$since\n$place\n$note"
        return Packet.create(PacketType.SOS, from, time, name, text.toByteArray())
    }

    /** Tells the sender that their SOS arrived here. */
    fun receipt(from: Identity, time: Long, name: String) =
        Packet.create(PacketType.SOS_RECEIPT, from, time, name, "$sender;$since".toByteArray())

    companion object {
        const val MAX_NOTE_CHARS = 140

        /** Null for anything malformed. A bad location is dropped but the call for help is kept. */
        fun from(packet: Packet): Alert? {
            val parts = packet.text.split('\n', limit = 4)
            if (parts.size != 4) return null
            val kind = AlertKind.of(parts[0].toIntOrNull()) ?: return null
            val since = parts[1].toLongOrNull() ?: return null
            return Alert(
                packet.sender, packet.name, kind, since, packet.timestamp,
                parseFix(parts[2]), parts[3].trim().take(MAX_NOTE_CHARS), packet.ttl,
            )
        }

        fun isReceiptFor(packet: Packet, sender: Long, since: Long) = packet.text == "$sender;$since"

        private fun parseFix(text: String): GeoFix? {
            val parts = text.split(';')
            if (parts.size != 4) return null
            val latitude = parts[0].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
            val longitude = parts[1].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
            val accuracy = parts[2].toFloatOrNull()?.takeIf { it in 0f..1_000_000f } ?: return null
            return GeoFix(latitude, longitude, accuracy, parts[3].toLongOrNull() ?: return null)
        }
    }
}
