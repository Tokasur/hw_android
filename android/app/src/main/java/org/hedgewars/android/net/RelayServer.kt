package org.hedgewars.android.net

import android.util.Base64
import android.util.Log
import org.hedgewars.android.engine.EngineProtocol
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Menu-process end of the match relay.
 *
 * The engine runs in another process, so its frames reach us over a loopback
 * socket carrying the engine's own framing untouched (see NetRelayClient).
 * This class is where they become server messages, and where server messages
 * become engine frames.
 *
 * Key presses are grouped before they go out. Servers count messages, not
 * bytes, and throw out whoever sends more than about 45 in 10 seconds or 54 in
 * 25 (rust/hedgewars-server core/flood.rs): one message per key, and a player
 * on the rope was gone in seconds. Waiting costs the others nothing: commands
 * carry the tick they belong to, and the engine itself only hands them over
 * about once a second.
 *
 * The engine quits the moment a match ends — it calls halt() without waiting
 * for anyone — so the final 'q' flushes before we tell the server the round is
 * over.
 */
class RelayServer(
    private val send: (List<String>) -> Unit,
    private val onRoundFinished: (correctly: Boolean) -> Unit,
    private val encode: (ByteArray) -> String = { Base64.encodeToString(it, Base64.NO_WRAP) },
) : Closeable {

    private val flusher = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "hw-net-flush").apply { isDaemon = true }
    }

    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1)
    }

    /** Port the game process must connect back to. */
    val port: Int get() = server.localPort

    private val thread = Thread({ run() }, "hw-net-relay")

    @Volatile
    private var engine: Socket? = null

    @Volatile
    private var out: OutputStream? = null

    @Volatile
    private var closing = false

    /** Match commands waiting to go out, already in engine wire format. */
    private val pending = java.io.ByteArrayOutputStream()

    /** Guarded by [pending], like the two below. */
    private var flushPlanned = false
    private var sentBefore = false
    private var lastSent = 0L

    fun start() {
        server.soTimeout = ACCEPT_TIMEOUT_MS
        thread.start()
    }

    /**
     * Hands frames from the server to the engine, exactly as received.
     *
     * The engine matches queued commands on an exact tick (uIO.pas
     * NetGetNextCmd): a frame held back or reordered freezes its queue for
     * good, so this writes through immediately.
     */
    fun toEngine(bytes: ByteArray) {
        val stream = out ?: return
        runCatching {
            synchronized(this) {
                stream.write(bytes)
                stream.flush()
            }
        }.onFailure { Log.w(TAG, "could not reach the engine: $it") }
    }

    private fun run() {
        var finished = false
        try {
            val client = server.accept()
            engine = client
            client.tcpNoDelay = true
            out = client.getOutputStream()
            val input = client.getInputStream()

            while (true) {
                val frame = EngineProtocol.read(input) ?: break
                if (frame.isEmpty()) continue
                when (frame[0].toInt().toChar()) {
                    // Chat and console lines are not match commands: they go
                    // to the server as themselves, but only after whatever
                    // came before them, or they would overtake it.
                    's' -> { flush(); send(listOf("CHAT", text(frame))) }
                    'b' -> { flush(); send(listOf("TEAMCHAT", text(frame))) }
                    '~' -> { flush(); send(listOf("CMD", text(frame))) }

                    'q' -> { finished = true; flush(); onRoundFinished(true); }
                    'Q', 'E' -> { finished = true; flush(); onRoundFinished(false) }

                    else -> {
                        if (isMatchCommand(frame)) enqueue(frame)
                    }
                }
            }
        } catch (e: Exception) {
            if (!closing) Log.w(TAG, "relay ended: $e")
        } finally {
            flush()
            // The engine process died without saying goodbye — a crash, or the
            // player killing the app. Either way the round is over, and the
            // server has to hear it or the room stays stuck in a match.
            if (!finished && !closing) onRoundFinished(false)
            runCatching { server.close() }
            flusher.shutdown()
        }
    }

    /** Buffers one command and plans the message that will carry it. */
    private fun enqueue(frame: ByteArray) = synchronized(pending) {
        pending.write(lengthPrefixed(frame))
        if (!flushPlanned) {
            flushPlanned = true
            val since = (System.nanoTime() - lastSent) / 1_000_000
            val wait = if (sentBefore) (MIN_INTERVAL_MS - since).coerceAtLeast(BURST_MS) else BURST_MS
            flusher.schedule({ flush() }, wait, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Sends everything buffered as one EM message, as the desktop does. Sends
     * under the lock: two threads flush, and the order must hold.
     */
    private fun flush(): Unit = synchronized(pending) {
        flushPlanned = false
        if (pending.size() == 0) return
        val bytes = pending.toByteArray()
        pending.reset()
        sentBefore = true
        lastSent = System.nanoTime()
        send(listOf("EM", encode(bytes)))
    }

    override fun close() {
        closing = true
        runCatching { server.close() }
    }

    /**
     * The server connection is gone: cuts the engine off too, so that the game
     * ends with an explanation. Left alone it would wait forever for moves
     * that can no longer arrive. Not for a round that ended normally, where
     * the same cut would be reported as a failure.
     */
    fun abort() {
        close()
        runCatching { engine?.close() }
    }

    private fun text(frame: ByteArray) =
        String(frame, 1, frame.size - 1, Charsets.UTF_8).trimEnd()

    private fun lengthPrefixed(frame: ByteArray) =
        ByteArray(frame.size + 1).also {
            it[0] = frame.size.toByte()
            frame.copyInto(it, 1)
        }

    private companion object {
        const val TAG = "HWRelay"
        const val ACCEPT_TIMEOUT_MS = 30_000

        /** Long enough for the rest of a burst to join its first command. */
        const val BURST_MS = 20L

        /** At most 42 messages in 25 seconds: under both limits, with room for chat. */
        const val MIN_INTERVAL_MS = 600L

        /**
         * Frames the engine sends to its frontend rather than to the other
         * players — the same set the demo recorder drops. Everything else is
         * a match command and belongs on the network.
         */
        const val CONTROL_KINDS = "?CEiQqmHsbVvW~"

        fun isMatchCommand(frame: ByteArray): Boolean {
            // Unsigned: slot commands are 0x80 and up, which would read as
            // negative and match nothing.
            val kind = (frame[0].toInt() and 0xFF).toChar()
            return kind !in CONTROL_KINDS
        }
    }
}
