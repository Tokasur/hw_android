package org.hedgewars.android.net

import org.hedgewars.android.config.GameConfig
import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.WeaponSet

/**
 * State of a network session, as the screens see it.
 *
 * Everything here is immutable and rebuilt on each server message: the session
 * is the single writer, the UI only reads.
 */

/** One room in the lobby list (ROOMS / ROOM ADD / ROOM UPD, 10 fields). */
data class RoomInfo(
    val flags: String,
    val name: String,
    val players: Int,
    val teams: Int,
    val master: String,
    val map: String,
    val script: String,
    val scheme: String,
    val ammo: String,
    val proto: Int,
) {
    /** A round is running; joining means spectating it. */
    val inGame: Boolean get() = 'g' in flags

    /** Password-protected. */
    val locked: Boolean get() = 'p' in flags

    /** Same version as ours; the server refuses entry to any other. */
    val compatible: Boolean get() = proto == NetProtocol.VERSION

    /** The master closed the room to newcomers. */
    val joinsRestricted: Boolean get() = 'j' in flags

    companion object {
        fun parse(fields: List<String>): RoomInfo? {
            if (fields.size < NetProtocol.ROOM_FIELDS) return null
            return RoomInfo(
                flags = fields[0],
                name = fields[1],
                players = fields[2].toIntOrNull() ?: 0,
                teams = fields[3].toIntOrNull() ?: 0,
                master = fields[4],
                map = fields[5],
                script = fields[6],
                scheme = fields[7],
                ammo = fields[8],
                proto = fields[9].toIntOrNull() ?: 0,
            )
        }
    }
}

/**
 * A connected player and the flags the server keeps on them (CLIENT_FLAGS):
 * r ready, u registered, i in a room, c contributor, g in game, h room master,
 * a server admin.
 */
data class NetPlayer(val nick: String, val flags: Set<Char> = emptySet()) {
    val ready: Boolean get() = 'r' in flags
    val master: Boolean get() = 'h' in flags
    val admin: Boolean get() = 'a' in flags
    val registered: Boolean get() = 'u' in flags
}

/** A chat line, tagged so the UI can colour it without re-parsing. */
data class ChatLine(val nick: String, val text: String, val kind: Kind) {
    enum class Kind { SAID, ME, SERVER, JOIN, LEAVE, WARNING, ERROR }
}

/**
 * A team as the room knows it: the protocol fields, plus what the server
 * assigns separately (TEAM_COLOR, HH_NUM).
 *
 * [local] means this device owns it — the one thing that decides whether the
 * engine drives the team or replays someone else's commands (erdriven).
 */
data class NetTeamEntry(
    val name: String,
    val grave: String,
    val fort: String,
    val voicepack: String,
    val flag: String,
    val owner: String,
    val difficulty: Int,
    /** Exactly 8 (hog name, hat) pairs; only the first [hogCount] play. */
    val hogs: List<Pair<String, String>>,
    val local: Boolean,
    val colorIndex: Int = 0,
    val hogCount: Int = 4,
    /** For our own teams, the name at home: see NetSession.addTeam. */
    val originalName: String = name,
)

/**
 * Room settings, mirroring what the master publishes through CFG.
 *
 * No field may be empty. The protocol cannot carry an empty field — it reads
 * as the end of the message — so publishing one would leave the server parsing
 * garbage for the rest of the session.
 */
data class NetGameSetup(
    val scheme: Scheme = Scheme.DEFAULT,
    val ammo: WeaponSet = WeaponSet.DEFAULT,
    val seed: String = GameConfig.newSeed(),
    val template: Int = 0,
    val theme: String = "Nature",
    val mapgen: Int = 0,
    val mazeSize: Int = 0,
    val featureSize: Int = 50,
    /**
     * Map name, or a generator token: "+rnd+", "+maze+", "+drawn+", "+perlin+",
     * "+forts+".
     */
    val map: String = "+rnd+",
    /** Game style, "Normal" meaning no script. */
    val script: String = "Normal",
) {
    /** True for a real map from Data/Maps, as opposed to generated terrain. */
    val isNamedMap: Boolean get() = map.isNotEmpty() && !map.startsWith("+")

    /**
     * Hand-drawn maps are not supported by this port: the room is playable for
     * everyone else, but not for us, and we say so rather than starting an
     * engine that would die generating the land.
     */
    val supported: Boolean get() = mapgen != MAPGEN_DRAWN

    companion object {
        const val MAPGEN_DRAWN = 3
    }
}

/** One-off things the session reports to the UI. */
sealed class NetEvent {
    data class Error(val message: String) : NetEvent()
    data class Warning(val message: String) : NetEvent()
    data class Disconnected(val reason: String?) : NetEvent()

    /** The nick is taken; ask for another and call retryNick. */
    data class NickTaken(val nick: String) : NetEvent()

    /** The room wants a password (NOTICE 2). */
    object RoomPasswordNeeded : NetEvent()

    /** Kicked out of a room, back to the lobby. */
    data class Kicked(val reason: String) : NetEvent()

    /**
     * [nick] is a registered name and the server wants its password; answer
     * with submitPassword. Only servers tied to the website's accounts do this.
     */
    data class PasswordNeeded(val nick: String) : NetEvent()

    /** The password was wrong. The server has already hung up on us. */
    data class AuthFailed(val nick: String) : NetEvent()
}
