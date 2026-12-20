package org.hedgewars.android.net

import org.hedgewars.android.config.Team
import org.hedgewars.android.engine.EngineProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Base64
import java.util.Collections

/**
 * The relay under a player who uses the rope: a lot of keys, very fast.
 *
 * Servers throw out whoever sends too many game messages, and a player thrown
 * out mid-match has their turns skipped until their team is declared gone.
 */
class RelayServerTest {

    private val port = NetProtocol.DEFAULT_PORT
    private val host: String = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .firstOrNull { it is Inet4Address }?.hostAddress ?: "127.0.0.1"

    private val open = mutableListOf<AutoCloseable>()

    @After
    fun cleanUp() = open.reversed().forEach { runCatching { it.close() } }

    /** A bare player: logs in, keeps what it hears, answers pings. */
    private inner class Player(val nick: String) {
        val heard: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())
        @Volatile var closed = false
        val client: NetClient = NetClient(host, port, onPacket = { p ->
            heard += p
            when (p[0]) {
                "PING" -> reply("PONG")
                "CONNECTED" -> { reply("NICK", nick); reply("PROTO", "${NetProtocol.VERSION}") }
            }
        }, onClosed = { closed = true })

        init { open += client; client.connect(); until("LOBBY:JOINED") { nick in it } }

        private fun reply(vararg f: String) { client.send(f.asList()) }

        fun until(cmd: String, match: (List<String>) -> Boolean = { true }) {
            val end = System.currentTimeMillis() + 8_000
            while (heard.toList().none { it[0] == cmd && match(it) }) {
                assertTrue("$nick never heard $cmd: ${heard.toList().takeLast(3)}",
                    System.currentTimeMillis() < end)
                Thread.sleep(10)
            }
        }
    }

    private fun addTeam(p: Player, name: String) {
        p.client.send(listOf("ADD_TEAM") + NetConfigCodec.addTeamToNet(Team(name = name, hogNames = List(8) { "Hog $it" }), 0))
        p.until("TEAM_ACCEPTED")
    }

    /** Frames as the engine writes them: command, then a 16-bit tick. */
    private fun key(c: Char, tick: Int) =
        byteArrayOf(3, c.code.toByte(), (tick shr 8).toByte(), tick.toByte())

    @Test
    fun `swinging on the rope does not get us thrown out`() {
        assumeTrue("no server", runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), 500) }
        }.isSuccess)
        val id = System.nanoTime() % 100000
        val swinger = Player("swing$id")
        val other = Player("other$id")
        swinger.client.send("CREATE_ROOM", "rope$id")
        swinger.until("JOINED")
        other.client.send("JOIN_ROOM", "rope$id")
        other.until("JOINED")
        addTeam(swinger, "Swingers")
        addTeam(other, "Others")
        // Two teams on the same colour are one clan, and one clan cannot play.
        swinger.client.send("TEAM_COLOR", "Others", "1")
        other.client.send("TOGGLE_READY")
        swinger.until("CLIENT_FLAGS") { "+r" in it[1] && other.nick in it }
        swinger.client.send("START_GAME")
        swinger.until("RUN_GAME")

        val relay = RelayServer(send = { swinger.client.send(it) }, onRoundFinished = {},
            encode = { Base64.getEncoder().encodeToString(it) })
        open += relay
        relay.start()
        val engine = Socket("127.0.0.1", relay.port)
        open += engine
        val sent = mutableListOf<Byte>()
        for (i in 0 until 120) {
            val frame = key("LlRrUuDd"[i % 8], i * 100)
            sent += frame.toList()
            engine.getOutputStream().run { write(frame); flush() }
            Thread.sleep(100)
        }
        Thread.sleep(1_500)

        assertTrue("thrown out: ${swinger.heard.toList().takeLast(2)}",
            !swinger.closed && swinger.heard.toList().none { it[0] == "BYE" || it[0] == "WARNING" })
        val received = other.heard.toList().filter { it[0] == "EM" }
            .flatMap { it.drop(1) }.flatMap { Base64.getDecoder().decode(it).toList() }
        assertEquals("every key, in order", sent, received)
    }
}
