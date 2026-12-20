package org.hedgewars.android.net

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.hedgewars.android.config.ConfigSerializer
import org.hedgewars.android.config.Scheme
import org.hedgewars.android.config.Team
import org.hedgewars.android.config.WeaponSet
import org.hedgewars.android.game.GameLauncher
import java.util.concurrent.Executors

/**
 * The network session: one connection, its state, and the commands the screens
 * can issue.
 *
 * A singleton on purpose. The connection has to outlive every screen — the
 * match itself runs in another process, which takes the whole game Activity
 * with it when the engine quits, and we still have to be sitting in the room
 * afterwards. Anything scoped to a screen or an Activity would drop the
 * connection mid-match.
 *
 * Message handling mirrors frontend-qt6/net/newnetclient.cpp; where behaviour
 * looks arbitrary it is quoted from there rather than reinvented.
 */
object NetSession {

    private const val TAG = "HWNetSession"

    /** Chat scrollback kept per view; older lines are dropped. */
    private const val CHAT_LIMIT = 300

    /** The server's own wording (rust/hedgewars-server handlers/strings.rs). */
    private const val AUTH_FAILED = "Authentication failed"

    private const val SERVER_NOT_GENUINE = "Server authentication error"

    enum class Phase {
        IDLE,
        CONNECTING,

        /** In the lobby: rooms are listed, chat works. */
        LOBBY,

        /** In a room, setting up. */
        ROOM,

        /** A match is running in the engine process. */
        GAME,
    }

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _rooms = MutableStateFlow<List<RoomInfo>>(emptyList())
    val rooms: StateFlow<List<RoomInfo>> = _rooms.asStateFlow()

    private val _lobbyPlayers = MutableStateFlow<List<NetPlayer>>(emptyList())
    val lobbyPlayers: StateFlow<List<NetPlayer>> = _lobbyPlayers.asStateFlow()

    private val _lobbyChat = MutableStateFlow<List<ChatLine>>(emptyList())
    val lobbyChat: StateFlow<List<ChatLine>> = _lobbyChat.asStateFlow()

    private val _roomChat = MutableStateFlow<List<ChatLine>>(emptyList())
    val roomChat: StateFlow<List<ChatLine>> = _roomChat.asStateFlow()

    private val _room = MutableStateFlow<RoomState?>(null)
    val room: StateFlow<RoomState?> = _room.asStateFlow()

    private val _motd = MutableStateFlow<String?>(null)
    val motd: StateFlow<String?> = _motd.asStateFlow()

    private val _events = MutableSharedFlow<NetEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<NetEvent> = _events.asSharedFlow()

    /** Our nickname as the server confirmed it (it may hand us a different one). */
    @Volatile
    var nick: String = ""
        private set

    @Volatile
    private var client: NetClient? = null

    /** Hash of the password for [nick], if the player gave us one. */
    @Volatile
    private var passwordHash: String? = null

    /** Salt of a password request we have not answered yet. */
    @Volatile
    private var serverSalt: String? = null

    /** Proof the server still owes us that it knows the password too. */
    @Volatile
    private var expectedProof: String? = null

    @Volatile
    private var pendingRoomJoin: String? = null

    /** Serializes connect/disconnect so a fast retry cannot leave two sockets. */
    private val control = Executors.newSingleThreadExecutor { r -> Thread(r, "hw-net-control") }

    /** Room state, including who we are in it. */
    data class RoomState(
        val name: String,
        val isChief: Boolean,
        val players: List<NetPlayer>,
        val teams: List<NetTeamEntry>,
        val setup: NetGameSetup,
        val myReady: Boolean,
        val inGame: Boolean,
    ) {
        val myTeams: List<NetTeamEntry> get() = teams.filter { it.local }
        val everyoneReady: Boolean
            get() = players.isNotEmpty() && players.all { it.ready || it.master }
    }

    // ------------------------------------------------------------ life cycle

    /**
     * Connects to [host]:[port] and asks for [wantedNick]. [savedHash] is the
     * remembered password hash for that nickname on that server, if any.
     *
     * Returns at once; watch [phase] and [events] for the outcome.
     */
    /**
     * Gives the session what it needs to launch a match later. Separate from
     * [connect] so the protocol can be exercised without an Android context.
     */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    fun connect(host: String, port: Int, wantedNick: String, savedHash: String? = null) {
        control.execute {
            disconnectNow()
            nick = wantedNick
            resetState()
            passwordHash = savedHash
            _phase.value = Phase.CONNECTING
            // Everything a socket reports is ignored once it is no longer the
            // session's socket. Without this, an old connection closing late —
            // after a quick reconnect, say — would tear down the new one's
            // state as if it had failed.
            var self: NetClient? = null
            val c = NetClient(
                host = host,
                port = port,
                onPacket = { packet -> if (self === client) handle(packet) },
                onClosed = { reason -> if (self === client) onClosed(reason) },
            )
            self = c
            client = c
            try {
                c.connect()
            } catch (e: Exception) {
                Log.w(TAG, "connect failed: $e")
                if (client === c) client = null
                _phase.value = Phase.IDLE
                emit(NetEvent.Disconnected(e.message))
            }
        }
    }

    fun disconnect() {
        control.execute { disconnectNow() }
    }

    private fun disconnectNow() {
        client?.close()
        client = null
        relay?.abort()
        relay = null
        _phase.value = Phase.IDLE
        resetState()
    }

    private fun onClosed(reason: String?) {
        client = null
        relay?.abort()
        relay = null
        _phase.value = Phase.IDLE
        emit(NetEvent.Disconnected(reason))
    }

    private fun resetState() {
        _rooms.value = emptyList()
        _lobbyPlayers.value = emptyList()
        _lobbyChat.value = emptyList()
        _roomChat.value = emptyList()
        _room.value = null
        _motd.value = null
        pendingRoomJoin = null
        pendingRoomCreated = false
        pendingTeams.clear()
        passwordHash = null
        serverSalt = null
        expectedProof = null
    }

    private fun send(vararg fields: String) {
        client?.send(fields.asList())
    }

    private fun send(fields: List<String>) {
        client?.send(fields)
    }

    private fun emit(event: NetEvent) {
        _events.tryEmit(event)
    }

    // --------------------------------------------------------------- actions

    /** Answers a [NetEvent.NickTaken] with another name. */
    fun retryNick(newNick: String, savedHash: String? = null) {
        nick = newNick
        passwordHash = savedHash
        send("NICK", newNick)
    }

    /** Answers a [NetEvent.PasswordNeeded]. */
    fun submitPassword(hash: String) {
        passwordHash = hash
        answerChallenge()
    }

    /** Answers the server's password request once both halves are there. */
    private fun answerChallenge() {
        val salt = serverSalt ?: return
        val hash = passwordHash ?: return
        serverSalt = null
        val challenge = NetAuth.Challenge(salt, hash)
        expectedProof = challenge.serverProof
        send("PASSWORD", challenge.clientProof, challenge.clientSalt)
    }

    /**
     * Drops the connection for a reason of our own. Detached first, so the
     * socket closing behind us cannot report a second, vaguer reason.
     */
    private fun abort(event: NetEvent) {
        val dropped = client
        client = null
        dropped?.close()
        disconnect()
        emit(event)
    }

    fun createRoom(name: String, password: String? = null) {
        pendingRoomJoin = name
        pendingRoomCreated = true
        if (password.isNullOrEmpty()) send("CREATE_ROOM", name)
        else send("CREATE_ROOM", name, password)
    }

    fun joinRoom(name: String, password: String? = null) {
        pendingRoomJoin = name
        pendingRoomCreated = false
        if (password.isNullOrEmpty()) send("JOIN_ROOM", name)
        else send("JOIN_ROOM", name, password)
    }

    /**
     * Whether the room we are entering is one we just created — remembered
     * rather than guessed from the room list, because the server announces a
     * new room to the lobby and confirms our entry as two separate messages,
     * in no guaranteed order. Guessing made us occasionally join our own room
     * as a guest, with no settings published and no way to start.
     */
    @Volatile
    private var pendingRoomCreated = false

    fun partRoom() {
        send("PART")
        // The server confirms with LOBBY:JOINED, but the desktop switches
        // straight away so the button cannot be pressed twice.
        _room.value = null
        _roomChat.value = emptyList()
        pendingTeams.clear()
        if (_phase.value == Phase.ROOM) _phase.value = Phase.LOBBY
    }

    fun toggleReady() = send("TOGGLE_READY")

    fun startGame() = send("START_GAME")

    /**
     * Offers one of our teams to the room.
     *
     * The server does not echo it back to us — it replies TEAM_ACCEPTED and
     * describes the team to everyone else — so we hold on to it here and add
     * it to the room ourselves once accepted.
     *
     * The team's fort must already be resolved: "random" is a marker that
     * means something only to us, and the other players would look for a fort
     * by that name and fail.
     *
     * A room holds one team per name, and everybody starts out with the same
     * built-in teams: if the name is taken, ours goes in under another one.
     */
    fun addTeam(team: Team, colorIndex: Int = 0) {
        val taken = _room.value?.teams?.map { it.name }.orEmpty()
        val renamed = team.copy(name = NetConfigCodec.freeTeamName(team.name, nick, taken))
        pendingTeams[renamed.name] = PendingTeam(renamed, team.name)
        send(listOf("ADD_TEAM") + NetConfigCodec.addTeamToNet(renamed, colorIndex))
    }

    /**
     * Takes one of our teams back out of the room.
     *
     * Removed from our own list right away, like the desktop does: the server
     * announces a successful removal to everyone EXCEPT whoever asked for it,
     * so waiting for confirmation would leave the team on screen forever — and
     * pressing the button again would ask to remove a team that is already
     * gone, which the server answers with an error.
     */
    fun removeTeam(name: String) {
        pendingTeams.remove(name)
        send("REMOVE_TEAM", name)
        _room.value?.let { r -> _room.value = r.copy(teams = r.teams.filterNot { it.name == name }) }
    }

    /** A team we offered: what we sent, and what it is called at home. */
    private class PendingTeam(val team: Team, val originalName: String)

    /** Teams waiting for the server's TEAM_ACCEPTED, by the name we sent. */
    private val pendingTeams = java.util.concurrent.ConcurrentHashMap<String, PendingTeam>()

    /**
     * Sends chat, or a server command when the line starts with '/'.
     *
     * "/me" is chat, everything else ("/callvote", "/vote", "/delegate"...)
     * goes to the server as CMD — the same split the desktop chat widget does,
     * and how voting works without a dedicated screen.
     *
     * Our own line is shown here, not on the way back: the server broadcasts
     * chat to everyone in the room EXCEPT the sender (roomOthersChans), so a
     * message we send never comes back to us. The desktop displays it locally
     * too. Commands are not echoed — whatever the server has to say about them
     * arrives as its own message.
     */
    fun sendChat(text: String) {
        if (text.isEmpty()) return
        if (text.startsWith("/") && !text.startsWith("/me ") && text != "/me") {
            send("CMD", text.substring(1))
            return
        }
        send("CHAT", text)
        if (text.startsWith("/me ")) {
            addChat(ChatLine(nick, text.removePrefix("/me "), ChatLine.Kind.ME))
        } else {
            addChat(ChatLine(nick, text, ChatLine.Kind.SAID))
        }
    }

    // ------------------------------------------------- room master: settings

    private fun chief(): Boolean = _room.value?.isChief == true

    fun setScheme(scheme: Scheme) {
        if (!chief()) return
        updateSetup { it.copy(scheme = scheme) }
        send(listOf("CFG", "SCHEME") + NetConfigCodec.schemeToNet(scheme))
    }

    fun setAmmo(set: WeaponSet) {
        if (!chief()) return
        updateSetup { it.copy(ammo = set) }
        send(listOf("CFG", "AMMO") + NetConfigCodec.ammoToNet(set))
    }

    fun setScript(script: String) {
        if (!chief()) return
        updateSetup { it.copy(script = script) }
        send("CFG", "SCRIPT", script)
    }

    fun setTheme(theme: String) {
        if (!chief()) return
        updateSetup { it.copy(theme = theme) }
        send("CFG", "THEME", theme)
    }

    fun setSeed(seed: String) {
        if (!chief()) return
        updateSetup { it.copy(seed = seed) }
        send("CFG", "SEED", seed)
    }

    /**
     * Publishes the map settings. MAP goes last, as the desktop does: it is
     * what makes everyone regenerate the preview, so the other settings have
     * to be in place first.
     */
    fun setMap(mapgen: Int, template: Int, mazeSize: Int, featureSize: Int, map: String) {
        if (!chief()) return
        updateSetup {
            it.copy(
                mapgen = mapgen, template = template,
                mazeSize = mazeSize, featureSize = featureSize, map = map,
            )
        }
        send("CFG", "MAPGEN", mapgen.toString())
        send("CFG", "TEMPLATE", template.toString())
        send("CFG", "MAZE_SIZE", mazeSize.toString())
        send("CFG", "FEATURE_SIZE", featureSize.toString())
        send("CFG", "MAP", map)
    }

    fun setHogCount(team: String, count: Int) {
        if (!chief()) return
        send("HH_NUM", team, count.toString())
    }

    fun setTeamColor(team: String, colorIndex: Int) {
        if (!chief()) return
        send("TEAM_COLOR", team, colorIndex.toString())
    }

    /**
     * Publishes the whole configuration, in the order the desktop uses when it
     * becomes master (gamecfgwidget fullNetConfig).
     */
    private fun sendFullConfig(setup: NetGameSetup) {
        send(listOf("CFG", "AMMO") + NetConfigCodec.ammoToNet(setup.ammo))
        send("CFG", "SEED", setup.seed)
        send("CFG", "TEMPLATE", setup.template.toString())
        send("CFG", "THEME", setup.theme)
        send(listOf("CFG", "SCHEME") + NetConfigCodec.schemeToNet(setup.scheme))
        send("CFG", "SCRIPT", setup.script)
        send("CFG", "MAPGEN", setup.mapgen.toString())
        send("CFG", "MAZE_SIZE", setup.mazeSize.toString())
        send("CFG", "FEATURE_SIZE", setup.featureSize.toString())
        send("CFG", "MAP", setup.map)
    }

    /** Config to publish when we create a room. Set before [createRoom]. */
    @Volatile
    var initialSetup: NetGameSetup = NetGameSetup()

    // ----------------------------------------------------------------- match

    @Volatile
    private var relay: RelayServer? = null

    /**
     * Application context and style lookup, handed over at connect time: the
     * session outlives every screen, so it cannot hold on to one.
     */
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var scriptForStyle: (String) -> String? = { null }

    /**
     * Resolves a room's game style ("Random Weapon") to a script path. Set by
     * the room screen, which is the part that can read the installed data.
     */
    fun useStyleResolver(resolver: (String) -> String?) {
        scriptForStyle = resolver
    }

    /** Set by the room screen: what the match needs and this device lacks. */
    @Volatile
    private var missingContent: (NetGameSetup, List<NetTeamEntry>) -> List<String> =
        { _, _ -> emptyList() }

    fun useContentCheck(check: (NetGameSetup, List<NetTeamEntry>) -> List<String>) {
        missingContent = check
    }

    /**
     * The server says the match starts. Build the engine's configuration from
     * the room — never from anything local, or the two sides would simulate
     * different games — open the relay and launch.
     */
    private fun onRunGame() {
        val state = _room.value
        val context = appContext
        if (state == null || context == null) {
            Log.e(TAG, "RUN_GAME with no room to play")
            send("ROUNDFINISHED", "0")
            return
        }
        if (!state.setup.supported) {
            emit(NetEvent.Error("This room's map is not supported by this version"))
            send("ROUNDFINISHED", "0")
            return
        }
        // The room screen keeps us from being ready in this case; this is for a
        // host who changed the settings at the last moment. Playing anyway
        // would crash (map, theme) or desync the match (style).
        val missing = missingContent(state.setup, state.teams)
        if (missing.isNotEmpty()) {
            emit(NetEvent.Error(missing.joinToString(" · ")))
            send("ROUNDFINISHED", "0")
            return
        }
        _phase.value = Phase.GAME

        val script = state.setup.script.takeIf { it != "Normal" }?.let { scriptForStyle(it) }
        val config = ConfigSerializer.netGame(state.setup, state.teams, script)

        val server = RelayServer(
            send = { fields -> client?.send(fields) },
            onRoundFinished = { correctly ->
                send("ROUNDFINISHED", if (correctly) "1" else "0")
                relay?.close()
                relay = null
                // The server clears everyone's ready flag itself, so there is
                // nothing to send back — just stop being in a game.
                if (_phase.value == Phase.GAME) _phase.value = Phase.ROOM
            },
        )
        relay?.close()
        relay = server
        server.start()
        GameLauncher(context).launchNetGame(config, server.port, nick)
    }

    // -------------------------------------------------------------- incoming

    private fun handle(packet: List<String>) {
        val cmd = packet[0]
        val args = packet.drop(1)
        when (cmd) {
            "PING" -> if (args.isEmpty()) send("PONG") else send("PONG", args[0])

            "CONNECTED" -> {
                val version = args.getOrNull(1)?.toIntOrNull() ?: 0
                if (version < NetProtocol.MIN_SERVER_VERSION) {
                    emit(NetEvent.Error("Server too old (version $version)"))
                    disconnect()
                    return
                }
                send("NICK", nick)
                send("PROTO", NetProtocol.VERSION.toString())
            }

            // The server may hand us a different nick than we asked for.
            "NICK" -> args.getOrNull(0)?.let { nick = it }

            "PROTO" -> Unit

            "LOBBY:JOINED" -> onLobbyJoined(args)
            "LOBBY:LEFT" -> onLobbyLeft(args)

            "ROOMS" -> _rooms.value = args.chunked(NetProtocol.ROOM_FIELDS)
                .mapNotNull { RoomInfo.parse(it) }

            "ROOM" -> onRoomListChange(args)

            "SERVER_MESSAGE" -> _motd.value = args.getOrNull(0)

            "CHAT" -> onChat(args)

            "CLIENT_FLAGS", "CF" -> onClientFlags(args)

            "JOINING" -> pendingRoomJoin = args.getOrNull(0)

            "JOINED" -> onJoined(args)

            "LEFT" -> onLeft(args)

            "KICKED" -> {
                leaveRoomLocally()
                emit(NetEvent.Kicked(args.getOrNull(0).orEmpty()))
            }

            "ROOMABANDONED" -> {
                leaveRoomLocally()
                emit(NetEvent.Warning("Room closed by its owner"))
            }

            "CFG" -> onCfg(args)
            "ADD_TEAM" -> onAddTeam(args)
            "REMOVE_TEAM" -> onRemoveTeam(args)
            "TEAM_ACCEPTED" -> onTeamAccepted(args)
            "TEAM_COLOR" -> onTeamColor(args)
            "HH_NUM" -> onHogCount(args)

            "RUN_GAME" -> onRunGame()

            "EM" -> for (chunk in args) {
                runCatching { Base64.decode(chunk, Base64.DEFAULT) }
                    .onSuccess { relay?.toEngine(it) }
                    .onFailure { Log.w(TAG, "unreadable EM chunk") }
            }

            "ROUND_FINISHED" -> {
                // Tells a spectator who joined mid-match to stop fast-
                // forwarding through the history it was handed.
                relay?.toEngine(byteArrayOf(1, 'o'.code.toByte()))
                if (_phase.value == Phase.GAME) _phase.value = Phase.ROOM
            }

            // This nickname is registered: prove it is ours.
            "ASKPASSWORD" -> {
                val salt = args.getOrNull(0).orEmpty()
                if (salt.length < NetAuth.MIN_SALT) {
                    abort(NetEvent.Error("Bad password request from the server"))
                } else {
                    serverSalt = salt
                    if (passwordHash == null) emit(NetEvent.PasswordNeeded(nick))
                    else answerChallenge()
                }
            }

            "SERVER_AUTH" -> {
                if (expectedProof != null && args.getOrNull(0) == expectedProof) expectedProof = null
                else abort(NetEvent.Error(SERVER_NOT_GENUINE))
            }

            "NOTICE" -> when (args.getOrNull(0)) {
                "0" -> emit(NetEvent.NickTaken(nick))
                "2" -> emit(NetEvent.RoomPasswordNeeded)
                else -> Log.d(TAG, "notice ${args.firstOrNull()}")
            }

            "ERROR" -> emit(NetEvent.Error(args.getOrNull(0) ?: "Unknown error"))
            "WARNING" -> emit(NetEvent.Warning(args.getOrNull(0).orEmpty()))

            "BYE" -> {
                val reason = args.getOrNull(0)
                abort(
                    if (reason == AUTH_FAILED) NetEvent.AuthFailed(nick)
                    else NetEvent.Disconnected(reason)
                )
            }

            "INFO" -> addChat(ChatLine("", args.joinToString(" "), ChatLine.Kind.SERVER))

            // Parsed and dropped: admin replies and settings we do not surface.
            "SERVER_VARS", "BANLIST", "REPLAY_START", "REDIRECT" ->
                Log.d(TAG, "ignored in this version: $cmd")

            else -> Log.d(TAG, "unhandled message: $cmd")
        }
    }

    private fun onLobbyJoined(nicks: List<String>) {
        val known = _lobbyPlayers.value.associateBy { it.nick }
        _lobbyPlayers.value = (_lobbyPlayers.value + nicks.filter { it !in known }
            .map { NetPlayer(it) })
            .distinctBy { it.nick }
        for (n in nicks) if (n != nick) {
            addChat(ChatLine(n, "", ChatLine.Kind.JOIN), _lobbyChat)
        }
        // Our own name in the list is the signal that the handshake is done.
        if (nick in nicks && _phase.value == Phase.CONNECTING) {
            // Let in without the proof it owed us: not the server it claims to be.
            if (expectedProof != null) abort(NetEvent.Error(SERVER_NOT_GENUINE))
            else _phase.value = Phase.LOBBY
        }
    }

    private fun onLobbyLeft(args: List<String>) {
        val who = args.getOrNull(0) ?: return
        _lobbyPlayers.value = _lobbyPlayers.value.filterNot { it.nick == who }
        addChat(ChatLine(who, args.getOrNull(1).orEmpty(), ChatLine.Kind.LEAVE), _lobbyChat)
    }

    private fun onRoomListChange(args: List<String>) {
        when (args.getOrNull(0)) {
            "ADD" -> RoomInfo.parse(args.drop(1))?.let { _rooms.value = _rooms.value + it }
            "UPD" -> {
                val oldName = args.getOrNull(1) ?: return
                val updated = RoomInfo.parse(args.drop(2)) ?: return
                _rooms.value = _rooms.value.map { if (it.name == oldName) updated else it }
                _room.value?.let { r ->
                    if (r.name == oldName) _room.value = r.copy(name = updated.name)
                }
            }
            "DEL" -> {
                val name = args.getOrNull(1) ?: return
                _rooms.value = _rooms.value.filterNot { it.name == name }
            }
        }
    }

    /**
     * Chat routing, as the desktop does it: a leading '[' marks a translated
     * server message and '(' an untranslated one; "/me " is an action.
     */
    private fun onChat(args: List<String>) {
        val from = args.getOrNull(0).orEmpty()
        val text = args.getOrNull(1).orEmpty()
        val line = when {
            from.startsWith("[") -> ChatLine("", text, ChatLine.Kind.SERVER)
            from.startsWith("(") -> ChatLine("", text, ChatLine.Kind.SERVER)
            text.startsWith("/me ") -> ChatLine(from, text.removePrefix("/me "), ChatLine.Kind.ME)
            else -> ChatLine(from, text, ChatLine.Kind.SAID)
        }
        addChat(line)
    }

    /**
     * Goes to wherever the player is looking, unless [target] says otherwise:
     * server-wide arrivals reach us inside a room too, and would drown its chat.
     */
    private fun addChat(
        line: ChatLine,
        target: MutableStateFlow<List<ChatLine>> =
            if (_phase.value == Phase.LOBBY) _lobbyChat else _roomChat,
    ) {
        target.value = (target.value + line).takeLast(CHAT_LIMIT)
    }

    private fun onClientFlags(args: List<String>) {
        val spec = args.getOrNull(0) ?: return
        if (spec.length < 2) return
        val adding = spec[0] == '+'
        val flags = spec.drop(1).toSet()
        val who = args.drop(1)

        fun apply(list: List<NetPlayer>) = list.map { p ->
            if (p.nick !in who) p
            else p.copy(flags = if (adding) p.flags + flags else p.flags - flags)
        }

        _lobbyPlayers.value = apply(_lobbyPlayers.value)
        _room.value?.let { r ->
            val players = apply(r.players)
            val mine = players.firstOrNull { it.nick == nick }
            _room.value = r.copy(
                players = players,
                myReady = mine?.ready ?: r.myReady,
                isChief = mine?.master ?: r.isChief,
                inGame = if ('g' in flags && nick in who) adding else r.inGame,
            )
        }
    }

    private fun onJoined(nicks: List<String>) {
        val existing = _room.value
        if (existing == null) {
            // First JOINED after CREATE_ROOM/JOIN_ROOM: we are in.
            val weCreated = pendingRoomCreated
            pendingRoomCreated = false
            val state = RoomState(
                name = pendingRoomJoin.orEmpty(),
                isChief = weCreated,
                players = nicks.map { NetPlayer(it) },
                teams = emptyList(),
                setup = if (weCreated) initialSetup else NetGameSetup(),
                myReady = false,
                inGame = false,
            )
            _room.value = state
            _roomChat.value = emptyList()
            _phase.value = Phase.ROOM
            if (weCreated) sendFullConfig(state.setup)
        } else {
            _room.value = existing.copy(
                players = (existing.players + nicks.map { NetPlayer(it) }).distinctBy { it.nick },
            )
            for (n in nicks) addChat(ChatLine(n, "", ChatLine.Kind.JOIN))
        }
    }

    private fun onLeft(args: List<String>) {
        val who = args.getOrNull(0) ?: return
        _room.value?.let { r ->
            _room.value = r.copy(players = r.players.filterNot { it.nick == who })
        }
        addChat(ChatLine(who, args.getOrNull(1).orEmpty(), ChatLine.Kind.LEAVE))
    }

    private fun leaveRoomLocally() {
        _room.value = null
        _roomChat.value = emptyList()
        pendingTeams.clear()
        _phase.value = Phase.LOBBY
    }

    private fun onCfg(args: List<String>) {
        val param = args.getOrNull(0) ?: return
        val values = args.drop(1)
        updateSetup { setup ->
            when (param) {
                "SCHEME" -> NetConfigCodec.schemeFromNet(values)?.let { setup.copy(scheme = it) } ?: setup
                "AMMO" -> NetConfigCodec.ammoFromNet(values)?.let { setup.copy(ammo = it) } ?: setup
                "SEED" -> setup.copy(seed = values.firstOrNull().orEmpty())
                "THEME" -> setup.copy(theme = values.firstOrNull() ?: setup.theme)
                "SCRIPT" -> setup.copy(script = values.firstOrNull() ?: setup.script)
                "MAP" -> setup.copy(map = values.firstOrNull().orEmpty())
                "MAPGEN" -> setup.copy(mapgen = values.firstOrNull()?.toIntOrNull() ?: setup.mapgen)
                "TEMPLATE" -> setup.copy(template = values.firstOrNull()?.toIntOrNull() ?: setup.template)
                "MAZE_SIZE" -> setup.copy(mazeSize = values.firstOrNull()?.toIntOrNull() ?: setup.mazeSize)
                "FEATURE_SIZE" ->
                    setup.copy(featureSize = values.firstOrNull()?.toIntOrNull() ?: setup.featureSize)
                "FULLMAPCONFIG" -> NetConfigCodec.applyFullMapConfig(setup, values)
                else -> setup.also { Log.d(TAG, "unhandled CFG $param") }
            }
        }
    }

    private fun updateSetup(block: (NetGameSetup) -> NetGameSetup) {
        _room.value?.let { r -> _room.value = r.copy(setup = block(r.setup)) }
    }

    private fun onAddTeam(args: List<String>) {
        val team = NetConfigCodec.teamFromNet(args, nick) ?: run {
            Log.w(TAG, "bad ADD_TEAM (${args.size} fields)")
            return
        }
        _room.value?.let { r ->
            _room.value = r.copy(teams = r.teams.filterNot { it.name == team.name } + team)
        }
    }

    /**
     * Our own team made it in. TEAM_COLOR and HH_NUM follow right after and
     * fill in what the server decided.
     */
    private fun onTeamAccepted(args: List<String>) {
        val name = args.getOrNull(0) ?: return
        val pending = pendingTeams.remove(name) ?: return
        val team = pending.team
        val hat = team.hat.ifEmpty { "NoHat" }
        val entry = NetTeamEntry(
            name = team.name,
            grave = team.grave,
            fort = team.fort,
            voicepack = team.voicepack,
            flag = team.flag,
            owner = nick,
            difficulty = team.difficulty,
            hogs = (0 until NetConfigCodec.HOGS_PER_TEAM).map { i ->
                team.hogNames.getOrElse(i) { "Hedgehog ${i + 1}" } to hat
            },
            local = true,
            originalName = pending.originalName,
        )
        _room.value?.let { r ->
            _room.value = r.copy(teams = r.teams.filterNot { it.name == name } + entry)
        }
    }

    private fun onRemoveTeam(args: List<String>) {
        val name = args.getOrNull(0) ?: return
        _room.value?.let { r -> _room.value = r.copy(teams = r.teams.filterNot { it.name == name }) }
    }

    private fun onTeamColor(args: List<String>) {
        val name = args.getOrNull(0) ?: return
        val color = args.getOrNull(1)?.toIntOrNull() ?: return
        mapTeam(name) { it.copy(colorIndex = color) }
    }

    private fun onHogCount(args: List<String>) {
        val name = args.getOrNull(0) ?: return
        val n = args.getOrNull(1)?.toIntOrNull() ?: return
        mapTeam(name) { it.copy(hogCount = n) }
    }

    private fun mapTeam(name: String, block: (NetTeamEntry) -> NetTeamEntry) {
        _room.value?.let { r ->
            _room.value = r.copy(teams = r.teams.map { if (it.name == name) block(it) else it })
        }
    }
}
