package org.hedgewars.android.engine

import android.util.Log
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket

/**
 * Game-process end of the match relay.
 *
 * Deliberately dumb: it forwards engine frames to the menu process and writes
 * back whatever comes the other way. All the protocol meaning lives on the
 * other side, where the server connection is — this side only has to be fast
 * and never hold anything back.
 *
 * @param onLost called when the menu process goes away mid-match, which means
 *   the match cannot continue.
 */
class NetRelayClient(
    private val relayPort: Int,
    private val onLost: () -> Unit,
) : Closeable {

    private var socket: Socket? = null

    @Volatile
    private var out: OutputStream? = null

    @Volatile
    private var closing = false

    private var reader: Thread? = null

    /** Frames produced before the socket is up; replayed on connect. */
    private val backlog = java.io.ByteArrayOutputStream()

    /**
     * Connects to the relay and starts feeding [connection] from it.
     *
     * Returns at once — the connect itself happens on the relay thread, since
     * this is called while setting the activity up. Frames produced in the
     * meantime are kept and sent in order as soon as the socket is up.
     */
    fun start(connection: GameConnection) {
        reader = Thread({
            try {
                val s = Socket(InetAddress.getByName("127.0.0.1"), relayPort)
                s.tcpNoDelay = true
                socket = s
                val stream = s.getOutputStream()
                synchronized(this) {
                    if (backlog.size() > 0) {
                        stream.write(backlog.toByteArray())
                        stream.flush()
                        backlog.reset()
                    }
                    out = stream
                }
                readLoop(s, connection)
            } catch (e: Exception) {
                if (!closing) {
                    Log.e(TAG, "could not reach the match relay: $e")
                    onLost()
                }
            }
        }, "hw-net-relay-client").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Forwards one engine frame. Called for every frame the engine sends, on
     * the IPC thread — writes through, no buffering: the engine quits without
     * warning at the end of a match, and anything still held here would be
     * lost.
     */
    fun onEngineFrame(payload: ByteArray) {
        if (payload.isEmpty() || closing) return
        runCatching {
            synchronized(this) {
                val stream = out
                if (stream == null) {
                    backlog.write(payload.size)
                    backlog.write(payload)
                } else {
                    stream.write(payload.size)
                    stream.write(payload)
                    stream.flush()
                }
            }
        }.onFailure { if (!closing) Log.w(TAG, "relay write failed: $it") }
    }

    private fun readLoop(socket: Socket, connection: GameConnection) {
        try {
            val input = socket.getInputStream()
            while (true) {
                val frame = EngineProtocol.read(input) ?: break
                if (frame.isEmpty()) continue
                // Straight through, framing included: these are the other
                // players' commands and the engine expects them on their tick.
                connection.sendRaw(
                    ByteArray(frame.size + 1).also {
                        it[0] = frame.size.toByte()
                        frame.copyInto(it, 1)
                    },
                )
            }
        } catch (e: Exception) {
            if (!closing) Log.w(TAG, "relay read ended: $e")
        } finally {
            if (!closing) onLost()
        }
    }

    override fun close() {
        closing = true
        runCatching { socket?.close() }
    }

    private companion object {
        const val TAG = "HWNetRelayClient"
    }
}
