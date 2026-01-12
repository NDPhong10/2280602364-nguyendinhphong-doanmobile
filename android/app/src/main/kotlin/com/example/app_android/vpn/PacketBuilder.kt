package com.example.app_android.vpn

import java.nio.ByteBuffer
import java.nio.ByteOrder

object PacketBuilder {

    fun buildUdpIpv4Packet(
        srcIp: String,
        dstIp: String,
        srcPort: Int,
        dstPort: Int,
        udpPayload: ByteArray
    ): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalLen = ipHeaderLen + udpHeaderLen + udpPayload.size

        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)

        // ===== IPv4 header =====
        val versionIhl = (4 shl 4) or (ipHeaderLen / 4)
        buf.put(versionIhl.toByte())         // Version + IHL
        buf.put(0.toByte())                  // DSCP/ECN
        buf.putShort(totalLen.toShort())     // Total length
        buf.putShort(0.toShort())            // Identification
        buf.putShort(0x4000.toShort())       // Flags/Fragment (Don't fragment)
        buf.put(64.toByte())                 // TTL
        buf.put(17.toByte())                 // Protocol UDP
        buf.putShort(0.toShort())            // Header checksum (fill later)
        buf.put(ipToBytes(srcIp))            // Src IP
        buf.put(ipToBytes(dstIp))            // Dst IP

        // ===== UDP header =====
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort((udpHeaderLen + udpPayload.size).toShort())
        buf.putShort(0.toShort())            // UDP checksum (fill later)

        // ===== Payload =====
        buf.put(udpPayload)

        val packet = buf.array()

        // IPv4 checksum
        val ipCsum = ipv4HeaderChecksum(packet, 0, ipHeaderLen)
        writeU16(packet, 10, ipCsum)

        // UDP checksum (optional but better)
        val udpCsum = udpChecksum(packet, 0, ipHeaderLen, udpHeaderLen + udpPayload.size)
        writeU16(packet, ipHeaderLen + 6, udpCsum)

        return packet
    }

    private fun ipToBytes(ip: String): ByteArray {
        val parts = ip.split(".")
        val out = ByteArray(4)
        for (i in 0..3) out[i] = (parts[i].toInt() and 0xFF).toByte()
        return out
    }

    private fun ipv4HeaderChecksum(pkt: ByteArray, off: Int, len: Int): Int {
        var sum = 0
        var i = off
        while (i < off + len) {
            if (i == off + 10) { // checksum field
                i += 2
                continue
            }
            val word = ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            sum += word
            sum = (sum and 0xFFFF) + (sum ushr 16)
            i += 2
        }
        sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private fun udpChecksum(pkt: ByteArray, ipOff: Int, udpOff: Int, udpLen: Int): Int {
        // Pseudo-header: srcIP(4) dstIP(4) zero(1) proto(1) udpLen(2)
        var sum = 0

        // src/dst ip
        for (i in 12 until 20 step 2) {
            val w = ((pkt[ipOff + i].toInt() and 0xFF) shl 8) or (pkt[ipOff + i + 1].toInt() and 0xFF)
            sum += w
        }
        // protocol + udp length
        sum += 17
        sum += udpLen

        // UDP header + payload
        var i = ipOff + udpOff
        val end = i + udpLen
        while (i + 1 < end) {
            // checksum field should be treated as 0 while computing
            if (i == ipOff + udpOff + 6) {
                i += 2
                continue
            }
            val w = ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            sum += w
            sum = (sum and 0xFFFF) + (sum ushr 16)
            i += 2
        }
        if (i < end) {
            // odd length
            val w = (pkt[i].toInt() and 0xFF) shl 8
            sum += w
        }

        // fold
        sum = (sum and 0xFFFF) + (sum ushr 16)
        sum = (sum and 0xFFFF) + (sum ushr 16)

        val res = sum.inv() and 0xFFFF
        // per RFC: checksum 0 means "no checksum", avoid 0 by using 0xFFFF
        return if (res == 0) 0xFFFF else res
    }

    private fun writeU16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 8) and 0xFF).toByte()
        b[off + 1] = (v and 0xFF).toByte()
    }
}
