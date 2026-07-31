package org.hedgewars.android.net

/**
 * Wire format of the Hedgewars network protocol.
 *
 * A message is a list of fields separated by newlines and closed by an empty
 * line: `"CHAT\nsomebody\nhello\n\n"`. The first field names the command.
 * Everything is UTF-8 text; there is no binary framing at this level (match
 * data travels base64-encoded inside `EM`).
 *
 * Mirrors frontend-qt6/net/newnetclient.cpp (RawSendNet / ClientRead).
 */
object NetProtocol {

    /** Protocol we speak — CMakeLists HEDGEWARS_PROTO_VER. */
    const val VERSION = 60

    /** Standard server port (hwconsts.h NETGAME_DEFAULT_PORT). */
    const val DEFAULT_PORT = 46631

    /** Oldest server we can talk to (hwconsts.cpp cMinServerVersion). */
    const val MIN_SERVER_VERSION = 3

    /** Fields of one room description in ROOMS / ROOM ADD / ROOM UPD. */
    const val ROOM_FIELDS = 10

    fun encode(fields: List<String>): ByteArray =
        (fields.joinToString("\n") + "\n\n").toByteArray(Charsets.UTF_8)

    /**
     * Pulls every complete message out of [buffer], leaving the unconsumed
     * tail behind.
     *
     * Leading empty fields are dropped: the server emits a stray newline when
     * a message's last field is empty (an empty BANLIST, for one), which would
     * otherwise show up as a nameless command. That is what the server's own
     * `takePacks` does.
     */
    fun drain(buffer: StringBuilder): List<List<String>> {
        val packets = mutableListOf<List<String>>()
        while (true) {
            val end = buffer.indexOf("\n\n")
            if (end < 0) return packets
            val fields = buffer.substring(0, end).split("\n").dropWhile { it.isEmpty() }
            buffer.delete(0, end + 2)
            if (fields.isNotEmpty()) packets += fields
        }
    }
}
