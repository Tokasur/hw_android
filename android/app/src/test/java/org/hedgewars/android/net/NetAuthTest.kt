package org.hedgewars.android.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Logging in under a registered nickname.
 *
 * The local server never asks for a password — only one tied to the website's
 * accounts does — so a scripted one stands in for it here.
 */
class NetAuthTest {

    private val salt = "c2VydmVyLXNhbHQtMTIzNDU2"
    private val hash = NetAuth.passwordHash("hérisson secret")

    private val server = ServerSocket(0)
    private val received = LinkedBlockingQueue<List<String>>()
    private val events = LinkedBlockingQueue<NetEvent>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    /** How the scripted server behaves once it has our proof. */
    private var afterPassword: (List<String>) -> List<List<String>> = { emptyList() }

    @Before
    fun start() {
        scope.launch { NetSession.events.collect { events += it } }
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        val out = socket.getOutputStream()
                        fun say(vararg f: String) = out.write(NetProtocol.encode(f.asList()))
                        say("CONNECTED", "test", "3")
                        val buffer = StringBuilder()
                        val input = socket.getInputStream().reader()
                        val chunk = CharArray(1024)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            buffer.appendRange(chunk, 0, n)
                            for (packet in NetProtocol.drain(buffer)) {
                                received += packet
                                when (packet[0]) {
                                    "PROTO" -> say("ASKPASSWORD", salt)
                                    "PASSWORD" -> afterPassword(packet).forEach {
                                        say(*it.toTypedArray())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @After
    fun stop() {
        NetSession.disconnect()
        scope.cancel()
        server.close()
    }

    private fun connect(savedHash: String? = null) =
        NetSession.connect("127.0.0.1", server.localPort, "registered", savedHash)

    private inline fun <reified T : NetEvent> await(): T {
        val e = events.poll(5, TimeUnit.SECONDS)
        assertTrue("expected ${T::class.simpleName}, got $e", e is T)
        return e as T
    }

    private fun awaitPassword(): List<String> {
        while (true) {
            val p = received.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no PASSWORD sent")
            if (p[0] == "PASSWORD") return p
        }
    }

    private fun awaitPhase(phase: NetSession.Phase) {
        val deadline = System.currentTimeMillis() + 5_000
        while (NetSession.phase.value != phase) {
            assertTrue("never reached $phase", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
    }

    /** Accepts us, proving it knows the password as a real server does. */
    private fun genuine(packet: List<String>): List<List<String>> {
        val expected = NetAuth.Challenge(salt, hash, clientSalt = packet[2])
        return if (packet[1] != expected.clientProof) listOf(listOf("BYE", "Authentication failed"))
        else listOf(listOf("SERVER_AUTH", expected.serverProof), listOf("LOBBY:JOINED", "registered"))
    }

    /** Values worked out separately, from the recipe in newnetclient.cpp. */
    @Test
    fun `the proofs match the desktop's`() {
        assertEquals("a355fbc8e19dfa008e8653a472ac9474", hash)
        val c = NetAuth.Challenge(
            salt, hash, clientSalt = "{client-salt}", protocol = NetProtocol.DESKTOP_VERSION,
        )
        assertEquals("50674f24c88ba33cdb4cf5270d10708cc831853e", c.clientProof)
        assertEquals("75a4cc467cce87c11f09dba82e67802d2c7e1954", c.serverProof)
    }

    @Test
    fun `a registered nick is asked for its password, then let in`() {
        afterPassword = ::genuine
        connect()
        assertEquals("registered", await<NetEvent.PasswordNeeded>().nick)
        NetSession.submitPassword(hash)
        awaitPhase(NetSession.Phase.LOBBY)
        assertNull(events.poll())
    }

    @Test
    fun `a remembered password is used without asking`() {
        afterPassword = ::genuine
        connect(savedHash = hash)
        awaitPhase(NetSession.Phase.LOBBY)
        assertNull(events.poll())
    }

    @Test
    fun `a wrong password is reported as such, and once`() {
        afterPassword = ::genuine
        connect(savedHash = NetAuth.passwordHash("wrong"))
        await<NetEvent.AuthFailed>()
        awaitPhase(NetSession.Phase.IDLE)
        assertNull(events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `the password itself never leaves`() {
        connect(savedHash = hash)
        val sent = awaitPassword()
        assertEquals(3, sent.size)
        assertTrue(sent.none { hash in it })
    }

    @Test
    fun `a server that cannot prove itself is dropped`() {
        afterPassword = { listOf(listOf("SERVER_AUTH", "0".repeat(40)), listOf("LOBBY:JOINED", "registered")) }
        connect(savedHash = hash)
        await<NetEvent.Error>()
        awaitPhase(NetSession.Phase.IDLE)
    }

    @Test
    fun `a server that skips the proof is dropped`() {
        afterPassword = { listOf(listOf("LOBBY:JOINED", "registered")) }
        connect(savedHash = hash)
        await<NetEvent.Error>()
        awaitPhase(NetSession.Phase.IDLE)
    }
}
