package com.example.app_android.vpn

import kotlin.math.ln

object RuleEngine {

    // ==========================
    // MODE
    // ==========================
    private const val DEMO_MODE = true   // 🔥 BẬT DEMO CHO ĐỒ ÁN

    // ==========================
    // THRESHOLD
    // ==========================
    private const val MIN_DOMAIN_LEN = 18
    private const val MIN_ENTROPY = 3.2
    private const val MIN_REPEAT = 3
    private const val MIN_INTERVAL = 15_000L
    private const val MAX_INTERVAL = 90_000L

    // ==========================
    // WHITELIST ROOT DOMAIN
    // ==========================
    private val whitelistRoots = setOf(
        "google.com",
        "googleapis.com",
        "youtube.com",
        "ytimg.com",
        "facebook.com",
        "fbcdn.net",
        "tiktok.com",
        "tiktokcdn.com",
        "zalo.me",
        "zaloapp.com",
        "apple.com",
        "icloud.com",
        "vivo.com.cn",
        "sentry.io"
    )

    // ==========================
    // DATA STRUCTURE
    // ==========================
    data class DnsHit(
        val time: Long,
        val domain: String
    )

    // srcIP → history
    private val history = mutableMapOf<String, MutableList<DnsHit>>()

    // ==========================
    // ENTRY
    // ==========================
    fun analyzeDns(
        domain: String,
        srcIp: String,
        dstIp: String,
        now: Long
    ): List<String> {

        val logs = mutableListOf<String>()

        val root = extractRootDomain(domain)

        // ---------- WHITELIST ----------
        if (root in whitelistRoots) {
            logs.add("INFO BENIGN [WHITELIST] $dstIp → $domain")
            return logs
        }

        // ---------- DEMO MODE ----------
        if (DEMO_MODE && domain.contains("evil-test")) {
            logs.add("🚨 ALERT [C2 BEACON][DEMO] $srcIp → $domain")
            return logs
        }

        // ---------- FEATURE ----------
        val len = domain.length
        val entropy = shannonEntropy(domain)

        logs.add(
            "INFO DNS $dstIp → $domain " +
            "(len=$len ent=${"%.2f".format(entropy)})"
        )

        if (len < MIN_DOMAIN_LEN || entropy < MIN_ENTROPY) return logs

        // ---------- HISTORY ----------
        val list = history.getOrPut(srcIp) { mutableListOf() }
        list.add(DnsHit(now, domain))
        if (list.size > 10) list.removeAt(0)

        if (list.size < MIN_REPEAT) return logs

        // ---------- INTERVAL ----------
        val intervals = list
            .takeLast(MIN_REPEAT)
            .zipWithNext { a, b -> b.time - a.time }

        val regular = intervals.all { it in MIN_INTERVAL..MAX_INTERVAL }

        if (regular) {
            logs.add(
                "🚨 ALERT [C2 BEACON] " +
                "$srcIp → $domain " +
                "(interval≈${intervals.average().toInt()}ms " +
                "entropy=${"%.2f".format(entropy)})"
            )
        }

        return logs
    }

    // ==========================
    // HELPERS
    // ==========================
    private fun extractRootDomain(domain: String): String {
        val parts = domain.split(".")
        if (parts.size < 2) return domain
        return parts.takeLast(2).joinToString(".")
    }

    private fun shannonEntropy(s: String): Double {
        val freq = mutableMapOf<Char, Int>()
        s.forEach { freq[it] = freq.getOrDefault(it, 0) + 1 }
        val len = s.length.toDouble()

        return freq.values.sumOf {
            val p = it / len
            -p * ln(p) / ln(2.0)
        }
    }
}
