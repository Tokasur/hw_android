package org.hedgewars.android.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Talks to a real Hedgewars server — by default the one on this machine
 * (tools/lan-server/run.sh).
 *
 * These tests skip themselves when no server answers, so the usual test run
 * stays green without one; point them elsewhere with
 * `-Dhw.lanServer=host:port`. They are the only place the handshake, the
 * server's own room bookkeeping and our parser meet, so when the protocol
 * drifts this is what notices.
 */
class NetSessionLanTest {

    private val host: String
    private val port: Int

    init {
        val spec = System.getProperty("hw.lanServer") ?: "${ownAddress()}:${NetProtocol.DEFAULT_PORT}"
        host = spec.substringBefore(':')
        port = spec.substringAfter(':', "${NetProtocol.DEFAULT_PORT}").toInt()
    }

    /**
     * This machine's network address. Not the loopback one: the server makes
     * whoever comes from there an administrator, and those skip its checks.
     */
    private fun ownAddress(): String = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is Inet4Address }?.hostAddress ?: "127.0.0.1"

    /** Second client, to watch what the server tells everyone else. */
    private var peer: NetClient? = null
    private val peerPackets = java.util.Collections.synchronizedList(mutableListOf<List<String>>())

    @Before
    fun requireServer() {
        assumeTrue("no server on $host:$port", reachable())
    }

    @After
    fun cleanUp() {
        NetSession.disconnect()
        peer?.close()
        peer = null
        peerPackets.clear()
        // The server keeps a name reserved briefly after a disconnect.
        Thread.sleep(200)
    }

    private fun reachable(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), 500) }
    }.isSuccess

    /** A nickname nobody else on the server will be using. */
    private fun testNick(tag: String) = "test_${tag}_${System.nanoTime() % 100000}"

    private fun waitUntil(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private fun connect(nick: String) {
        NetSession.connect(host, port, nick)
        // Generous: these tests open several clients in quick succession, and
        // a busy machine can make the handshake take a moment.
        waitUntil("lobby as $nick", timeoutMs = 15_000) {
            NetSession.phase.value == NetSession.Phase.LOBBY
        }
    }

    /** Connects a bare second client and runs it through the handshake. */
    private fun connectPeer(nick: String, version: Int = NetProtocol.VERSION): NetClient {
        val c = NetClient(
            host = host, port = port,
            onPacket = { packet ->
                peerPackets += packet
                when (packet[0]) {
                    "PING" -> peer?.send(listOf("PONG"))
                    "CONNECTED" -> {
                        peer?.send(listOf("NICK", nick))
                        peer?.send(listOf("PROTO", version.toString()))
                    }
                }
            },
            onClosed = {},
        )
        peer = c
        c.connect()
        waitUntil("peer $nick in lobby") {
            peerPackets.any { it[0] == "LOBBY:JOINED" && nick in it }
        }
        return c
    }

    private fun peerSaw(cmd: String, predicate: (List<String>) -> Boolean = { true }) =
        peerPackets.toList().any { it[0] == cmd && predicate(it) }

    @Test
    fun `handshake reaches the lobby and the server confirms our nick`() {
        val nick = testNick("hand")
        connect(nick)
        assertEquals(nick, NetSession.nick)
    }

    @Test
    fun `the server greets us with a message of the day`() {
        connect(testNick("motd"))
        waitUntil("server message") { NetSession.motd.value != null }
    }

    /**
     * The server answers a duplicate nick with NOTICE 0, not an error — the
     * client is expected to ask for another name and carry on.
     */
    @Test
    fun `a taken nick is reported so we can pick another`() {
        val nick = testNick("dup")
        connectPeer(nick)

        var taken: NetEvent.NickTaken? = null
        val collector = Thread {
            kotlinx.coroutines.runBlocking {
                NetSession.events.collect { if (it is NetEvent.NickTaken) taken = it }
            }
        }
        collector.isDaemon = true
        collector.start()
        Thread.sleep(100)

        NetSession.connect(host, port, nick)
        waitUntil("nick-taken notice") { taken != null }

        val free = testNick("dup2")
        NetSession.retryNick(free)
        waitUntil("lobby after renaming") { NetSession.phase.value == NetSession.Phase.LOBBY }
        assertEquals(free, NetSession.nick)
    }

    @Test
    fun `creating a room puts us in it as its master`() {
        connect(testNick("room"))
        val room = "salle_${System.nanoTime() % 100000}"
        NetSession.createRoom(room)
        waitUntil("room joined") { NetSession.phase.value == NetSession.Phase.ROOM }

        val state = NetSession.room.value!!
        assertEquals(room, state.name)
        assertTrue("we created it, so we run it", state.isChief)

        NetSession.partRoom()
        waitUntil("back in the lobby") { NetSession.phase.value == NetSession.Phase.LOBBY }
    }

    @Test
    fun `a room we create shows up in another client's list`() {
        connect(testNick("list"))
        connectPeer(testNick("watch"))
        val room = "vue_${System.nanoTime() % 100000}"
        NetSession.createRoom(room)
        waitUntil("room joined") { NetSession.phase.value == NetSession.Phase.ROOM }

        waitUntil("peer sees the room appear") {
            peerSaw("ROOM") { it.getOrNull(1) == "ADD" && room in it }
        }
        NetSession.partRoom()
    }

    /**
     * The config a master publishes has to survive the server round trip.
     *
     * The peer has to be in the room to see it: settings only go to a room's
     * own clients, never to the lobby.
     */
    @Test
    fun `the settings we publish come back unchanged to another client`() {
        connect(testNick("cfg"))
        val peerNick = testNick("cfgpeer")
        connectPeer(peerNick)
        val room = "cfg_${System.nanoTime() % 100000}"
        NetSession.initialSetup = NetGameSetup(
            scheme = org.hedgewars.android.config.Scheme.DEFAULT.copy(
                name = "Pro Mode", turnTimeSec = 15, infiniteAttacks = true,
            ),
            seed = "{fixed-seed}",
            theme = "Bamboo",
            map = "+rnd+",
        )
        NetSession.createRoom(room)
        waitUntil("room joined") { NetSession.phase.value == NetSession.Phase.ROOM }

        peer!!.send(listOf("JOIN_ROOM", room))
        waitUntil("peer receives the scheme") {
            peerSaw("CFG") { it.getOrNull(1) == "SCHEME" }
        }
        val scheme = peerPackets.toList()
            .first { it[0] == "CFG" && it.getOrNull(1) == "SCHEME" }
            .drop(2)
        val parsed = NetConfigCodec.schemeFromNet(scheme)!!
        assertEquals("Pro Mode", parsed.name)
        assertEquals(15, parsed.turnTimeSec)
        assertTrue(parsed.infiniteAttacks)

        waitUntil("peer receives the theme") {
            peerSaw("CFG") { it.getOrNull(1) == "THEME" && it.getOrNull(2) == "Bamboo" }
        }
        NetSession.partRoom()
    }

    @Test
    fun `chat reaches the other client`() {
        val nick = testNick("chat")
        connect(nick)
        connectPeer(testNick("chatpeer"))
        NetSession.sendChat("bonjour")
        waitUntil("peer receives the message") {
            peerSaw("CHAT") { it.getOrNull(1) == nick && it.getOrNull(2) == "bonjour" }
        }
    }

    /**
     * The server broadcasts chat to everyone but the sender, so our own line
     * has to be shown as we send it or it is never seen at all.
     */
    @Test
    fun `our own message appears in our own chat`() {
        val nick = testNick("echo")
        connect(nick)
        NetSession.sendChat("coucou")
        waitUntil("our line is in the log") {
            NetSession.lobbyChat.value.any {
                it.nick == nick && it.text == "coucou" && it.kind == ChatLine.Kind.SAID
            }
        }
    }

    @Test
    fun `an action is shown as an action, and a command is not echoed`() {
        connect(testNick("act"))
        NetSession.sendChat("/me danse")
        waitUntil("the action is in the log") {
            NetSession.lobbyChat.value.any { it.text == "danse" && it.kind == ChatLine.Kind.ME }
        }
        val before = NetSession.lobbyChat.value.size
        NetSession.sendChat("/help")
        Thread.sleep(300)
        // Whatever the server answers is its own message; we add nothing.
        assertTrue(
            "a command must not be echoed as our chat",
            NetSession.lobbyChat.value.none { it.text == "/help" },
        )
        assertTrue(NetSession.lobbyChat.value.size >= before)
    }

    @Test
    fun `a protected room only opens with its password`() {
        connect(testNick("owner"))
        val room = "locked ${System.nanoTime() % 100000}"
        NetSession.createRoom(room, "sesame ouvre")
        waitUntil("the room") { NetSession.phase.value == NetSession.Phase.ROOM }
        val guest = connectPeer(testNick("guest"))
        guest.send(listOf("JOIN_ROOM", room))
        waitUntil("a refusal") { peerSaw("NOTICE") { it[1] == "2" } }
        guest.send(listOf("JOIN_ROOM", room, "sesame"))
        waitUntil("another") { peerPackets.toList().count { it == listOf("NOTICE", "2") } == 2 }
        assertTrue(!peerSaw("JOINED"))
        guest.send(listOf("JOIN_ROOM", room, "sesame ouvre"))
        waitUntil("the way in") { peerSaw("JOINED") }
    }

    @Test
    fun `we are asked again after a wrong room password`() {
        val room = "locked ${System.nanoTime() % 100000}"
        connectPeer(testNick("owner")).send(listOf("CREATE_ROOM", room, "sesame"))
        waitUntil("their room") { peerSaw("JOINED") }
        connect(testNick("guest"))
        waitUntil("the room, marked as locked") {
            NetSession.rooms.value.any { it.name == room && it.locked }
        }
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch {
            NetSession.events.collect { if (it is NetEvent.RoomPasswordNeeded) asked.incrementAndGet() }
        }
        NetSession.joinRoom(room, "wrong")
        waitUntil("the question") { asked.get() == 1 }
        assertEquals(NetSession.Phase.LOBBY, NetSession.phase.value)
        NetSession.joinRoom(room, "sesame")
        waitUntil("the way in") { NetSession.phase.value == NetSession.Phase.ROOM }
        scope.cancel()
    }

    @Test
    fun `a desktop player cannot enter our room`() {
        connect(testNick("droid"))
        val room = "droid ${System.nanoTime() % 100000}"
        NetSession.createRoom(room)
        waitUntil("the room") { NetSession.phase.value == NetSession.Phase.ROOM }
        val desktop = connectPeer(testNick("desktop"), NetProtocol.DESKTOP_VERSION)
        desktop.send(listOf("JOIN_ROOM", room))
        waitUntil("the refusal") { peerSaw("WARNING") }
        assertTrue(!peerSaw("JOINED"))
        assertEquals(1, NetSession.room.value!!.players.size)
    }

    @Test
    fun `we cannot enter a desktop player's room`() {
        val room = "desktop ${System.nanoTime() % 100000}"
        val desktop = connectPeer(testNick("desktop"), NetProtocol.DESKTOP_VERSION)
        desktop.send(listOf("CREATE_ROOM", room))
        waitUntil("their room") { peerSaw("JOINED") }
        connect(testNick("droid"))
        waitUntil("their room in our list") { NetSession.rooms.value.any { it.name == room } }
        assertTrue(!NetSession.rooms.value.first { it.name == room }.compatible)
        NetSession.joinRoom(room)
        Thread.sleep(500)
        assertEquals(NetSession.Phase.LOBBY, NetSession.phase.value)
    }

    /** On a busy server, every stranger logging in would drown the room's chat. */
    @Test
    fun `someone joining the server is not announced in our room`() {
        connect(testNick("quiet"))
        NetSession.createRoom("quiet ${System.nanoTime() % 100000}")
        waitUntil("the room") { NetSession.phase.value == NetSession.Phase.ROOM }
        val stranger = testNick("stranger")
        connectPeer(stranger)
        waitUntil("the arrival in the lobby's chat") {
            NetSession.lobbyChat.value.any { it.nick == stranger }
        }
        assertTrue(NetSession.roomChat.value.none { it.nick == stranger })
    }

    /**
     * A successful removal is announced to everyone EXCEPT the client that
     * asked for it, so the team has to leave our own list right away. Pressing
     * the button twice used to earn "the team you tried to remove does not
     * exist".
     */
    @Test
    fun `a team we remove leaves our list at once`() {
        connect(testNick("rm"))
        val room = "rm_${System.nanoTime() % 100000}"
        NetSession.createRoom(room)
        waitUntil("room joined") { NetSession.phase.value == NetSession.Phase.ROOM }

        val team = org.hedgewars.android.config.Team(
            name = "Equipe_${System.nanoTime() % 10000}",
            hogNames = (1..8).map { "Herisson $it" },
            fort = "Plane",
        )
        NetSession.addTeam(team)
        waitUntil("team accepted") {
            NetSession.room.value?.teams?.any { it.name == team.name } == true
        }

        NetSession.removeTeam(team.name)
        assertTrue(
            "removed teams must disappear without waiting for the server",
            NetSession.room.value!!.teams.none { it.name == team.name },
        )

        // And it can be offered again, which is what a player would do next.
        NetSession.addTeam(team)
        waitUntil("team accepted again") {
            NetSession.room.value?.teams?.any { it.name == team.name } == true
        }
        NetSession.partRoom()
    }

    @Test
    fun `a team we add is accepted and described back to us`() {
        connect(testNick("team"))
        val room = "team_${System.nanoTime() % 100000}"
        NetSession.createRoom(room)
        waitUntil("room joined") { NetSession.phase.value == NetSession.Phase.ROOM }

        val team = org.hedgewars.android.config.Team(
            name = "Equipe_${System.nanoTime() % 10000}",
            hogNames = (1..8).map { "Herisson $it" },
            fort = "Plane",
            hat = "chef",
        )
        NetSession.addTeam(team)
        waitUntil("team echoed back") {
            NetSession.room.value?.teams?.any { it.name == team.name } == true
        }

        val entry = NetSession.room.value!!.teams.first { it.name == team.name }
        assertTrue("our own team must be marked local, that is what drives erdriven", entry.local)
        assertEquals("Plane", entry.fort)
        assertEquals("chef", entry.hogs[0].second)
        assertTrue("the server assigns the hedgehog count", entry.hogCount > 0)

        NetSession.partRoom()
    }
}
