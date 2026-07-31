package org.hedgewars.android.net

import android.util.Log
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Socket to a Hedgewars server: framing in, framing out, nothing else.
 *
 * Messages arrive on the reader thread and leave on a single writer thread, so
 * the order we send in is the order the server sees, and no caller ever blocks
 * on the network. Protocol meaning lives in [NetSession].
 *
 * There is no TLS here: this version targets servers on your own network,
 * where the official frontend does not use it either.
 */
class NetClient(
    private val host: String,
    private val port: Int,
    private val onPacket: (List<String>) -> Unit,
    private val onClosed: (reason: String?) -> Unit,
) : Closeable {

    private val socket = Socket()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "hw-net-write") }
    private val reader = Thread({ readLoop() }, "hw-net-read")

    @Volatile
    private var out: OutputStream? = null

    @Volatile
    private var closing = false

    /**
     * Connects and starts pumping. Blocking: call from a background thread.
     * Throws on failure to connect, so the UI can report why.
     */
    fun connect(timeoutMs: Int = CONNECT_TIMEOUT_MS) {
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        out = socket.getOutputStream()
        reader.start()
    }

    /** Queues one message. Returns immediately. */
    fun send(vararg fields: String) = send(fields.asList())

    fun send(fields: List<String>) {
        if (closing) return
        // An empty field reads as the end of the message, so sending one would
        // split it in two and leave every later message misaligned. Dropping
        // the message is bad; corrupting the rest of the session is worse.
        if (fields.isEmpty() || fields.any { it.isEmpty() }) {
            Log.e(TAG, "refusing to send a message with an empty field: $fields")
            return
        }
        val bytes = NetProtocol.encode(fields)
        runCatching {
            writer.execute {
                val stream = out ?: return@execute
                runCatching {
                    stream.write(bytes)
                    stream.flush()
                }.onFailure { Log.w(TAG, "send failed: $it") }
            }
        }
    }

    private fun readLoop() {
        var reason: String? = null
        try {
            val input = InputStreamReader(socket.getInputStream(), Charsets.UTF_8)
            val buffer = StringBuilder()
            val chunk = CharArray(READ_CHUNK)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                buffer.appendRange(chunk, 0, n)
                for (packet in NetProtocol.drain(buffer)) onPacket(packet)
            }
        } catch (e: Exception) {
            if (!closing) {
                reason = e.message
                Log.w(TAG, "read loop ended: $e")
            }
        } finally {
            if (!closing) onClosed(reason)
        }
    }

    /**
     * Says goodbye and tears down. The QUIT is best-effort: the server drops us
     * anyway on close, this just spares everyone a ping timeout.
     */
    override fun close() {
        if (closing) return
        closing = true
        runCatching {
            val stream = out
            if (stream != null && socket.isConnected) {
                stream.write(NetProtocol.encode(listOf("QUIT", "by user")))
                stream.flush()
            }
        }
        runCatching { socket.close() }
        writer.shutdownNow()
    }

    private companion object {
        const val TAG = "HWNetClient"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_CHUNK = 4096
    }
}
