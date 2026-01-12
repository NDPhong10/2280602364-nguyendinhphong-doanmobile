package com.example.app_android.vpn

object DnsParser {

    fun parseDomain(data: ByteArray, offset: Int, len: Int): String? {
        if (len < offset + 12) return null

        val qdCount = readU16(data, offset + 4)
        if (qdCount <= 0) return null

        var idx = offset + 12
        val sb = StringBuilder()

        // QNAME: [len][label]...[0]
        while (idx < len) {
            val l = data[idx].toInt() and 0xFF
            if (l == 0) { idx++; break }
            if (l > 63) return null
            if (idx + l >= len) return null
            sb.append(String(data, idx + 1, l)).append(".")
            idx += (1 + l)
        }

        val domain = sb.toString().trimEnd('.')
        if (domain.isEmpty()) return null
        return domain
    }

    /**
     * ✅ HÀM MỚI – DÙNG CHO DNS PROXY LOOP
     * UDP payload chính là DNS packet → offset = 0
     */
    fun parseDomainFromUdpPayload(payload: ByteArray): String? {
        return parseDomain(payload, 0, payload.size)
    }

    private fun readU16(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }
}
