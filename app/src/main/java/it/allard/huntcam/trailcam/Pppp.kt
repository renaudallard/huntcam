/*
 * Copyright (c) 2026, Renaud Allard <renaud@allard.it>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF
 * THE POSSIBILITY OF SUCH DAMAGES.
 */

package it.allard.huntcam.trailcam

import it.allard.huntcam.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.Locale
import kotlin.coroutines.coroutineContext

/*
 * The CS2 "PPPP" peer to peer protocol on a LAN, as TrailCam cameras
 * speak it. Every datagram is F1, a type and a big endian payload length.
 * The phone broadcasts LAN_SEARCH to port 32108; the camera answers with
 * PUNCH_PKT carrying its device id, the phone echoes it and the camera
 * confirms with P2P_RDY. Data then flows on 8 channels as DRW packets
 * with a 16 bit sequence number each, acknowledged by DRW_ACK lists.
 * Nothing is encrypted on a LAN: no P2P key is set for these cameras.
 */

internal const val PPPP_SEARCH_PORT = 32108
internal const val PPPP_CHANNELS = 8
internal const val PPPP_MAX_DATA = 1024

internal const val MSG_LAN_SEARCH = 0x30
internal const val MSG_PUNCH = 0x41
internal const val MSG_P2P_RDY = 0x42
internal const val MSG_DRW = 0xD0
internal const val MSG_DRW_ACK = 0xD1
internal const val MSG_ALIVE = 0xE0
internal const val MSG_ALIVE_ACK = 0xE1
internal const val MSG_CLOSE = 0xF0

private const val MAGIC = 0xF1
private const val DRW_MAGIC = 0xD1
private const val HEADER = 4

/** A device id: prefix, serial number and check code, as in LBCS-000000-CCCJJ. */
internal data class Did(val prefix: String, val serial: Int, val check: String) {
    /** The 20 bytes PUNCH_PKT and P2P_RDY carry. */
    fun bytes(): ByteArray {
        val b = ByteArray(DID_BYTES)
        prefix.toByteArray(Charsets.US_ASCII).copyInto(b, 0)
        putU32(b, 8, serial)
        check.toByteArray(Charsets.US_ASCII).copyInto(b, 12)
        return b
    }

    override fun toString() = "%s-%06d-%s".format(Locale.ROOT, prefix, serial, check)

    companion object {
        const val DID_BYTES = 20

        fun parse(s: String): Did {
            val p = s.uppercase().split('-')
            if (p.size != 3) throw IllegalArgumentException("bad device id $s")
            val serial = p[1].toIntOrNull()
            // Each text field gets 8 bytes, NUL terminated.
            if (p[0].length !in 1..7 || p[2].length !in 1..7 || serial == null || serial < 0) {
                throw IllegalArgumentException("bad device id $s")
            }
            return Did(p[0], serial, p[2])
        }

        /** The id in a datagram's payload, or null when it is too short. */
        fun read(b: ByteArray, off: Int, len: Int): Did? {
            if (len < DID_BYTES) return null
            return Did(cString(b, off, 8), u32(b, off + 8), cString(b, off + 12, 8))
        }

        private fun cString(b: ByteArray, off: Int, max: Int): String {
            var n = 0
            while (n < max && b[off + n] != 0.toByte()) n++
            return String(b, off, n, Charsets.US_ASCII)
        }
    }
}

internal fun ppppPacket(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
    val b = ByteArray(HEADER + payload.size)
    b[0] = MAGIC.toByte()
    b[1] = type.toByte()
    putU16(b, 2, payload.size)
    payload.copyInto(b, HEADER)
    return b
}

internal fun drwPacket(channel: Int, seq: Int, data: ByteArray, off: Int, len: Int): ByteArray {
    val b = ByteArray(HEADER + 4 + len)
    b[0] = MAGIC.toByte()
    b[1] = MSG_DRW.toByte()
    putU16(b, 2, 4 + len)
    b[4] = DRW_MAGIC.toByte()
    b[5] = channel.toByte()
    putU16(b, 6, seq)
    data.copyInto(b, 8, off, off + len)
    return b
}

internal fun drwAckPacket(channel: Int, seqs: IntArray, count: Int): ByteArray {
    val b = ByteArray(HEADER + 4 + 2 * count)
    b[0] = MAGIC.toByte()
    b[1] = MSG_DRW_ACK.toByte()
    putU16(b, 2, 4 + 2 * count)
    b[4] = DRW_MAGIC.toByte()
    b[5] = channel.toByte()
    putU16(b, 6, count)
    for (i in 0 until count) putU16(b, 8 + 2 * i, seqs[i])
    return b
}

/** Signed distance from [b] to [a] in 16 bit serial number arithmetic. */
internal fun seqDiff(a: Int, b: Int): Int = ((a - b) and 0xFFFF).toShort().toInt()

private fun putU16(b: ByteArray, off: Int, v: Int) {
    b[off] = (v shr 8).toByte()
    b[off + 1] = v.toByte()
}

private fun putU32(b: ByteArray, off: Int, v: Int) {
    putU16(b, off, v ushr 16)
    putU16(b, off + 2, v)
}

private fun u16(b: ByteArray, off: Int): Int = ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

private fun u32(b: ByteArray, off: Int): Int = (u16(b, off) shl 16) or u16(b, off + 2)

/**
 * One PPPP session with a camera. A single thread receives, acknowledges,
 * retransmits and keeps the session alive; [write] only queues. Each
 * channel reads as a byte stream through [input]. [onLost] is called once
 * when the camera closes the session or stops answering, never after
 * [close].
 */
internal class PpppSession(
    private val socket: DatagramSocket,
    val peer: SocketAddress,
    private val onLost: (String) -> Unit,
) : Closeable {
    private val lock = Object()
    private val tx = Array(PPPP_CHANNELS) { Tx() }
    private val rx = Array(PPPP_CHANNELS) { Rx() }
    private val inputs = Array(PPPP_CHANNELS) { ChannelInput(it) }

    /** Why the session ended, null while it runs. */
    @Volatile
    private var ended: String? = null
    private var lastRx = now()
    private var lastAlive = 0L
    private var srtt = INITIAL_RTT_MS
    private val thread = Thread(::run, "pppp")

    private class Out(val seq: Int, val packet: ByteArray) {
        var firstSentAt = 0L
        var sentAt = 0L
        var tries = 0
    }

    private class Tx {
        var nextSeq = 0
        val queued = ArrayDeque<Out>()
        val inFlight = LinkedHashMap<Int, Out>()
    }

    private class Rx {
        var expected = 0
        val early = HashMap<Int, ByteArray>()
        val ready = ArrayDeque<ByteArray>()
        var readOffset = 0
        var buffered = 0
        val acks = IntArray(ACK_BATCH)
        var ackCount = 0
        var ackSince = 0L
    }

    init {
        socket.soTimeout = TICK_MS
        thread.isDaemon = true
        thread.start()
        // Lets the camera use a larger send window, as the vendor client does.
        send(drwAckPacket(PROBE_CHANNEL, intArrayOf(PROBE_SEQ), 1))
    }

    val isOpen: Boolean get() = ended == null

    fun input(channel: Int): InputStream = inputs[channel]

    /** Packets of [channel] waiting or in flight, not yet acknowledged. */
    fun unacked(channel: Int): Int = synchronized(lock) { tx[channel].queued.size + tx[channel].inFlight.size }

    /** Queue [data] on [channel], cut into DRW packets. */
    fun write(channel: Int, data: ByteArray) {
        synchronized(lock) {
            ended?.let { throw IOException("session closed: $it") }
            val t = tx[channel]
            var off = 0
            while (off < data.size) {
                val n = minOf(PPPP_MAX_DATA, data.size - off)
                t.queued.addLast(Out(t.nextSeq, drwPacket(channel, t.nextSeq, data, off, n)))
                t.nextSeq = (t.nextSeq + 1) and 0xFFFF
                off += n
            }
        }
    }

    /** Safe on the main thread: the session thread says goodbye and closes the socket. */
    override fun close() {
        if (end(CLOSED)) AppLog.i(TAG, "closing session with $peer")
    }

    /** Mark the session over; true for the first caller only. */
    private fun end(why: String): Boolean {
        synchronized(lock) {
            if (ended != null) return false
            ended = why
            lock.notifyAll()
        }
        return true
    }

    private fun lost(why: String) {
        if (!end(why)) return
        AppLog.w(TAG, "session with $peer lost: $why")
        socket.close()
        onLost(why)
    }

    private fun run() {
        val buf = ByteArray(RECV_MAX)
        val p = DatagramPacket(buf, buf.size)
        while (ended == null) {
            try {
                p.setLength(buf.size)
                socket.receive(p)
                if (p.socketAddress == peer) handle(buf, p.length)
            } catch (_: SocketTimeoutException) {
                // A tick: time to flush, retransmit and check liveness.
            } catch (e: IOException) {
                if (ended == null) lost("socket: ${e.message}")
                break
            }
            tick()
        }
        if (ended == CLOSED) send(ppppPacket(MSG_CLOSE))
        socket.close()
    }

    private fun handle(b: ByteArray, len: Int) {
        if (len < HEADER || (b[0].toInt() and 0xFF) != MAGIC || u16(b, 2) != len - HEADER) return
        val type = b[1].toInt() and 0xFF
        lastRx = now()
        when (type) {
            MSG_DRW -> if (len > 8 && (b[4].toInt() and 0xFF) == DRW_MAGIC) data(b, len)
            MSG_DRW_ACK -> if (len >= 8 && (b[4].toInt() and 0xFF) == DRW_MAGIC) acked(b, len)
            MSG_ALIVE -> send(ppppPacket(MSG_ALIVE_ACK))
            // The camera repeats P2P_RDY when it misses us: answer as alive.
            MSG_P2P_RDY -> send(ppppPacket(MSG_ALIVE))
            MSG_CLOSE -> lost("camera closed the session")
        }
    }

    private fun data(b: ByteArray, len: Int) {
        val ch = b[5].toInt() and 0xFF
        if (ch >= PPPP_CHANNELS) return lost("data on channel $ch")
        val seq = u16(b, 6)
        val r = rx[ch]
        synchronized(lock) {
            val ahead = seqDiff(seq, r.expected)
            // Past the buffer limit, new data is neither kept nor acked, so
            // the camera sends it again later.
            if (ahead >= 0 && r.buffered >= MAX_BUFFERED) return
            if (r.ackCount == 0) r.ackSince = now()
            r.acks[r.ackCount++] = seq
            if (ahead >= 0 && !r.early.containsKey(seq)) {
                r.early[seq] = b.copyOfRange(8, len)
                r.buffered += len - 8
                // Hand over what is now in order.
                while (true) {
                    val next = r.early.remove(r.expected) ?: break
                    r.ready.addLast(next)
                    r.expected = (r.expected + 1) and 0xFFFF
                }
                lock.notifyAll()
            }
        }
        if (r.ackCount >= ACK_BATCH) flushAcks(ch)
    }

    private fun acked(b: ByteArray, len: Int) {
        val ch = b[5].toInt() and 0xFF
        if (ch >= PPPP_CHANNELS) return lost("ack on channel $ch")
        val n = minOf(u16(b, 6), (len - 8) / 2)
        val t = tx[ch]
        val now = now()
        synchronized(lock) {
            for (i in 0 until n) {
                val o = t.inFlight.remove(u16(b, 8 + 2 * i)) ?: continue
                // Karn: only packets sent once give a round trip sample.
                if (o.tries == 1) srtt = (7 * srtt + (now - o.sentAt)) / 8
            }
        }
    }

    private fun tick() {
        val now = now()
        for (ch in 0 until PPPP_CHANNELS) {
            val r = rx[ch]
            if (r.ackCount > 0 && now - r.ackSince >= TICK_MS) flushAcks(ch)
            sendData(tx[ch], now)
        }
        val quiet = now - lastRx
        if (quiet > SESSION_TIMEOUT_MS) return lost("no answer for ${quiet}ms")
        if (quiet >= ALIVE_MS && now - lastAlive >= ALIVE_MS) {
            lastAlive = now
            send(ppppPacket(MSG_ALIVE))
        }
    }

    private fun flushAcks(ch: Int) {
        val r = rx[ch]
        val packet = synchronized(lock) {
            if (r.ackCount == 0) return
            drwAckPacket(ch, r.acks, r.ackCount).also { r.ackCount = 0 }
        }
        send(packet)
    }

    /** Retransmit what timed out, then send queued packets while the window allows. */
    private fun sendData(t: Tx, now: Long) {
        val out = ArrayList<ByteArray>()
        synchronized(lock) {
            val rto = (2 * srtt).coerceIn(MIN_RTO_MS, MAX_RTO_MS)
            for (o in t.inFlight.values) {
                // Doubled at each try, not to flood a link that stalls.
                if (now - o.sentAt < minOf(rto shl minOf(o.tries - 1, 5), MAX_RTO_MS)) continue
                // As long as the session timeout: a Wi-Fi stall of a few seconds is survived.
                if (now - o.firstSentAt > SESSION_TIMEOUT_MS) return lost("packet ${o.seq} never acknowledged")
                o.sentAt = now
                o.tries++
                out += o.packet
            }
            while (t.inFlight.size < WINDOW) {
                val o = t.queued.removeFirstOrNull() ?: break
                o.firstSentAt = now
                o.sentAt = now
                o.tries = 1
                t.inFlight[o.seq] = o
                out += o.packet
            }
        }
        out.forEach(::send)
    }

    private fun send(packet: ByteArray) {
        try {
            socket.send(DatagramPacket(packet, packet.size, peer))
        } catch (e: IOException) {
            if (ended == null) AppLog.w(TAG, "send to $peer: ${e.message}")
        }
    }

    /** Blocking byte stream of one channel; throws once the session ended. */
    private inner class ChannelInput(private val ch: Int) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val r = rx[ch]
            synchronized(lock) {
                while (r.ready.isEmpty()) {
                    ended?.let { throw IOException("session closed: $it") }
                    lock.wait()
                }
                val head = r.ready.first()
                val n = minOf(len, head.size - r.readOffset)
                head.copyInto(b, off, r.readOffset, r.readOffset + n)
                r.readOffset += n
                r.buffered -= n
                if (r.readOffset == head.size) {
                    r.ready.removeFirst()
                    r.readOffset = 0
                }
                return n
            }
        }

        override fun available(): Int = synchronized(lock) {
            val r = rx[ch]
            r.ready.sumOf { it.size } - r.readOffset
        }
    }

    companion object {
        private const val TAG = "pppp"
        private const val TICK_MS = 10
        private const val RECV_MAX = 1500
        private const val ACK_BATCH = 17
        private const val WINDOW = 64
        private const val INITIAL_RTT_MS = 50L
        private const val MIN_RTO_MS = 30L
        private const val MAX_RTO_MS = 1000L
        private const val ALIVE_MS = 1000L
        private const val SESSION_TIMEOUT_MS = 7000L
        private const val MAX_BUFFERED = 4 * 1024 * 1024
        private const val PROBE_CHANNEL = 7
        private const val PROBE_SEQ = 0xAAAA
        private const val CLOSED = "closed"
        private const val SEARCH_EVERY_MS = 100L

        private fun now() = System.nanoTime() / 1_000_000

        /**
         * Find the camera with [did] on the local network and open a session.
         * [targets] replaces the broadcast addresses, for tests.
         */
        suspend fun connect(
            did: Did,
            timeoutMs: Long,
            onLost: (String) -> Unit,
            targets: List<SocketAddress> = broadcastTargets(),
        ): PpppSession {
            // Not cancelled from outside: a session made just as the caller is
            // cancelled would be dropped unclosed. The loop checks [job] itself.
            val job = coroutineContext.job
            val session = withContext(Dispatchers.IO + NonCancellable) { search(did, timeoutMs, onLost, targets, job) }
            if (!job.isActive) {
                session.close()
                job.ensureActive()
            }
            return session
        }

        private fun search(
            did: Did,
            timeoutMs: Long,
            onLost: (String) -> Unit,
            targets: List<SocketAddress>,
            job: Job,
        ): PpppSession {
            val socket = DatagramSocket()
            try {
                socket.broadcast = true
                socket.soTimeout = TICK_MS
                val id = did.bytes()
                val search = ppppPacket(MSG_LAN_SEARCH)
                AppLog.i(TAG, "searching $did from port ${socket.localPort} via $targets")
                val buf = ByteArray(RECV_MAX)
                val p = DatagramPacket(buf, buf.size)
                val deadline = now() + timeoutMs
                var lastSearch = 0L
                while (now() < deadline) {
                    job.ensureActive()
                    if (now() - lastSearch >= SEARCH_EVERY_MS) {
                        lastSearch = now()
                        for (t in targets) {
                            try {
                                socket.send(DatagramPacket(search, search.size, t))
                            } catch (e: IOException) {
                                AppLog.w(TAG, "search via $t: ${e.message}")
                            }
                        }
                    }
                    try {
                        p.setLength(buf.size)
                        socket.receive(p)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val len = p.length
                    if (len < HEADER || (buf[0].toInt() and 0xFF) != MAGIC || u16(buf, 2) != len - HEADER) continue
                    val type = buf[1].toInt() and 0xFF
                    if (type != MSG_PUNCH && type != MSG_P2P_RDY) continue
                    val from = Did.read(buf, HEADER, len - HEADER)
                    if (from != did) {
                        AppLog.i(TAG, "ignoring device $from at ${p.socketAddress}")
                        continue
                    }
                    if (type == MSG_PUNCH) {
                        socket.send(DatagramPacket(ppppPacket(MSG_PUNCH, id), HEADER + id.size, p.socketAddress))
                    } else {
                        AppLog.i(TAG, "connected to $did at ${p.socketAddress}")
                        return PpppSession(socket, p.socketAddress, onLost)
                    }
                }
                throw IOException("camera $did not found")
            } catch (e: Throwable) {
                socket.close()
                throw e
            }
        }

        /** Every interface's IPv4 broadcast address and the limited broadcast, on the search port. */
        private fun broadcastTargets(): List<SocketAddress> {
            val out = LinkedHashSet<InetAddress>()
            try {
                for (nif in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (a in nif.interfaceAddresses) {
                        if (a.address is Inet4Address) a.broadcast?.let(out::add)
                    }
                }
            } catch (e: IOException) {
                AppLog.w(TAG, "cannot list interfaces", e)
            }
            out += InetAddress.getByName("255.255.255.255")
            return out.map { InetSocketAddress(it, PPPP_SEARCH_PORT) }
        }
    }
}
