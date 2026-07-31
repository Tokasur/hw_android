package org.hedgewars.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Framing: fields joined by newlines, message closed by a blank line. */
class NetProtocolTest {

    private fun drain(s: String, buffer: StringBuilder = StringBuilder()) =
        NetProtocol.drain(buffer.append(s))

    @Test
    fun `a message is fields joined by newlines and closed by a blank line`() {
        assertEquals("CHAT\nbob\nhi\n\n", String(NetProtocol.encode(listOf("CHAT", "bob", "hi"))))
    }

    @Test
    fun `several messages arrive in one read`() {
        val packets = drain("PING\n\nCHAT\nbob\nhi\n\n")
        assertEquals(listOf(listOf("PING"), listOf("CHAT", "bob", "hi")), packets)
    }

    @Test
    fun `a partial message waits for the rest`() {
        val buffer = StringBuilder()
        assertTrue(drain("CHAT\nbo", buffer).isEmpty())
        assertEquals(listOf(listOf("CHAT", "bob", "hi")), drain("b\nhi\n\n", buffer))
    }

    /**
     * The server emits a stray newline when a message's last field is empty
     * (an empty BANLIST does it); those leading blanks must go, or the command
     * name would come out empty.
     */
    @Test
    fun `leading empty fields are dropped`() {
        assertEquals(listOf(listOf("BANLIST")), drain("\nBANLIST\n\n"))
    }

    @Test
    fun `an entirely empty message is not reported as a command`() {
        assertTrue(drain("\n\n").isEmpty())
    }

    /**
     * The protocol cannot carry an empty field: an empty field IS the
     * terminator, wherever it appears. A message containing one arrives split
     * in two, and a trailing one leaves a stray newline that surfaces as a
     * leading blank on the next message — which is why those get dropped
     * above. The server's own takePacks behaves identically; this is the
     * protocol, not a limitation of this parser.
     */
    @Test
    fun `an empty field terminates the message wherever it appears`() {
        assertEquals(listOf(listOf("CHAT", "bob"), listOf("hi")), drain("CHAT\nbob\n\nhi\n\n"))

        val buffer = StringBuilder()
        assertEquals(listOf(listOf("CHAT", "bob")), drain("CHAT\nbob\n\n\n", buffer))
        assertEquals("\n", buffer.toString())
        assertEquals(listOf(listOf("PING")), drain("PING\n\n", buffer))
    }

    @Test
    fun `text is utf-8`() {
        val packets = drain(String(NetProtocol.encode(listOf("CHAT", "café", "à bientôt"))))
        assertEquals(listOf(listOf("CHAT", "café", "à bientôt")), packets)
    }
}
