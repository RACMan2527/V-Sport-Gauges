// Adapted from zakwakian/obd2-reader (MIT). See assets/licenses/obd2-reader.txt.
package com.aatorque.stats.obd

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Shared request/response logic for adapters that expose a plain byte stream
 * (Bluetooth Classic RFCOMM and Wi-Fi TCP).
 *
 * A background thread reads the stream as bytes arrive and hands them to a [PromptBuffer], so a
 * command gets its reply the moment the adapter's '>' prompt comes in, without checking the link
 * over and over while it waits.
 */
abstract class StreamTransport : ObdTransport {

    @Volatile protected var input: InputStream? = null
    @Volatile protected var output: OutputStream? = null

    /** How long the next command waits for a timed-out command's late reply (see [LATE_REPLY_WAIT_MS]). */
    protected open val lateReplyWaitMs: Long = LATE_REPLY_WAIT_MS

    /** The most one reply may be, and the most leftover bytes dropped before a command ([MAX_REPLY_CHARS]). */
    protected open val maxReplyChars: Int = MAX_REPLY_CHARS

    /** Reads one connection's stream on its own thread, into its own buffer. */
    private inner class Reader(val stream: InputStream) : Runnable {
        val replies = PromptBuffer(lateReplyWaitMs, maxReplyChars)

        /** Why the stream stopped, once it has. */
        @Volatile var failure: String? = null

        /** True from the moment a read returns bytes until they are in [replies]. */
        @Volatile var handingOver = false

        override fun run() {
            val chunk = ByteArray(256)
            try {
                while (true) {
                    val n = stream.read(chunk)
                    if (n < 0) {
                        failure = "Adapter closed the connection"
                        break
                    }
                    if (n == 0) continue
                    handingOver = true
                    replies.append(chunk, n)
                    handingOver = false
                }
            } catch (e: IOException) {
                failure = if (input !== stream) "Disconnected" else (e.message ?: "Adapter closed the connection")
            } finally {
                handingOver = false
                replies.wake()
            }
        }

        /** What a command waiting on this connection should fail with, if anything. */
        fun problem(): String? = if (input !== stream) "Disconnected" else failure
    }

    @Volatile private var reader: Reader? = null

    /** The reader for the current connection, started the first time a command is sent on it. */
    @Synchronized
    private fun readerFor(inp: InputStream): Reader {
        reader?.let { if (it.stream === inp) return it }
        val r = Reader(inp)
        reader = r
        Thread(r, "obd-adapter-reader").apply { isDaemon = true }.start()
        return r
    }

    override fun exchange(command: String, timeoutMs: Long): String {
        ReadOnlyGuard.checkCommand(command)
        val inp = input ?: throw IOException("Not connected")
        val out = output ?: throw IOException("Not connected")
        val r = readerFor(inp)

        settle(r)
        // Drops a timed-out command's late reply (waiting a moment for it) and anything else left
        // over. An adapter that keeps sending fills the buffer and is refused.
        r.replies.prepare { r.problem() }

        out.write((command + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        return r.replies.awaitReply(command, timeoutMs) { r.problem() }
    }

    /**
     * Gives the reader a moment (at most [SETTLE_MS]) to take in bytes that are already waiting, so
     * leftovers from before this command are dropped with the rest instead of read as its reply.
     * Nearly always there are none and this returns at once.
     */
    private fun settle(r: Reader) {
        val deadline = System.currentTimeMillis() + SETTLE_MS
        while (r.failure == null && (r.handingOver || availableOrZero(r.stream) > 0)) {
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(1)
        }
    }

    private fun availableOrZero(stream: InputStream): Int =
        try { stream.available() } catch (e: IOException) { 0 }

    private companion object {
        const val SETTLE_MS = 50L
    }
}
