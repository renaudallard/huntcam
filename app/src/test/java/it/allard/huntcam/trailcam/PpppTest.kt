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

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

class PpppTest {

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val did = Did.parse("LBCS-000000-CCCJJ")

    @Test
    fun deviceId() {
        assertEquals(Did("LBCS", 0, "CCCJJ"), did)
        assertEquals("LBCS-000000-CCCJJ", did.toString())
        assertArrayEquals(
            hex("F1 41 00 14 4C 42 43 53 00 00 00 00 00 00 00 00 43 43 43 4A 4A 00 00 00"),
            ppppPacket(MSG_PUNCH, did.bytes()),
        )
        assertEquals(did, Did.read(did.bytes(), 0, Did.DID_BYTES))
    }

    @Test
    fun dataPackets() {
        val hello = "hello".toByteArray()
        assertArrayEquals(hex("F1 D0 00 09 D1 00 00 00 68 65 6C 6C 6F"), drwPacket(0, 0, hello, 0, hello.size))
        assertArrayEquals(hex("F1 D1 00 08 D1 00 00 02 00 00 00 01"), drwAckPacket(0, intArrayOf(0, 1), 2))
        assertEquals(1, seqDiff(0, 0xFFFF))
        assertEquals(-1, seqDiff(0xFFFF, 0))
    }

    /** A camera on the loopback that loses a packet in five both ways. */
    private class FakeCamera : Thread("fake-camera") {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val received = java.io.ByteArrayOutputStream()
        private val id = Did.parse("LBCS-000000-CCCJJ").bytes()
        private var expected = 0
        private val early = HashMap<Int, ByteArray>()
        private val lossy = Random(1)

        init {
            isDaemon = true
            socket.soTimeout = 20
        }

        private fun send(b: ByteArray, to: java.net.SocketAddress) {
            if (b[1] == MSG_DRW.toByte() && lossy.nextInt(5) == 0) return
            socket.send(DatagramPacket(b, b.size, to))
        }

        override fun run() {
            val buf = ByteArray(1500)
            // Keyed by channel and sequence number.
            val unacked = LinkedHashMap<Pair<Int, Int>, ByteArray>()
            var peer: java.net.SocketAddress? = null
            val payload = ByteArray(5000) { it.toByte() }
            while (!socket.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(p)
                } catch (_: SocketTimeoutException) {
                    // Resend what was not acknowledged.
                    peer?.let { to -> unacked.values.forEach { send(it, to) } }
                    continue
                } catch (_: java.io.IOException) {
                    break
                }
                if (lossy.nextInt(5) == 0) continue
                val type = buf[1].toInt() and 0xFF
                when (type) {
                    MSG_LAN_SEARCH -> socket.send(DatagramPacket(ppppPacket(MSG_PUNCH, id), 24, p.socketAddress))
                    MSG_PUNCH -> {
                        peer = p.socketAddress
                        val rdy = ppppPacket(MSG_P2P_RDY, id)
                        repeat(4) { socket.send(DatagramPacket(rdy, rdy.size, p.socketAddress)) }
                        // The camera greets on channel 0, then sends 5000 bytes on channel 3.
                        val ack = "ACK".toByteArray()
                        unacked[0 to 0] = drwPacket(0, 0, ack, 0, ack.size)
                        var off = 0
                        var seq = 0
                        while (off < payload.size) {
                            val n = minOf(PPPP_MAX_DATA, payload.size - off)
                            unacked[3 to seq] = drwPacket(3, seq++, payload, off, n)
                            off += n
                        }
                    }
                    MSG_DRW -> {
                        val seq = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                        socket.send(DatagramPacket(drwAckPacket(buf[5].toInt(), intArrayOf(seq), 1), 10, p.socketAddress))
                        if (seq >= expected) early[seq] = buf.copyOfRange(8, p.length)
                        while (true) {
                            received.write(early.remove(expected) ?: break)
                            expected++
                        }
                    }
                    MSG_DRW_ACK -> {
                        val ch = buf[5].toInt()
                        val n = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                        for (i in 0 until n) {
                            unacked.remove(ch to (((buf[8 + 2 * i].toInt() and 0xFF) shl 8) or (buf[9 + 2 * i].toInt() and 0xFF)))
                        }
                    }
                    MSG_ALIVE -> socket.send(DatagramPacket(ppppPacket(MSG_ALIVE_ACK), 4, p.socketAddress))
                }
            }
        }
    }

    @Test
    fun sessionOverALossyLink() {
        val cam = FakeCamera()
        cam.start()
        val target = InetSocketAddress(InetAddress.getLoopbackAddress(), cam.socket.localPort)
        val s = runBlocking { PpppSession.connect(did, 10_000, {}, listOf(target)) }
        try {
            assertEquals("ACK", String(s.input(0).readExactly(3)))
            val data = s.input(3).readExactly(5000)
            assertArrayEquals(ByteArray(5000) { it.toByte() }, data)
            val out = ByteArray(3000) { (it * 3).toByte() }
            s.write(0, out)
            val deadline = System.currentTimeMillis() + 10_000
            while (cam.received.size() < out.size && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertArrayEquals(out, cam.received.toByteArray())
            assertTrue(s.isOpen)
        } finally {
            s.close()
            cam.socket.close()
        }
    }
}
