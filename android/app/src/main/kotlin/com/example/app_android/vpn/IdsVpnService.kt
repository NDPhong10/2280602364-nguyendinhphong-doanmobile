package com.example.app_android.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue

class IdsVpnService : VpnService() {

    companion object {
        @Volatile var isRunning = false
        private val logQueue = ConcurrentLinkedQueue<String>()

        fun drainLogs(): List<String> {
            val out = mutableListOf<String>()
            while (true) out.add(logQueue.poll() ?: break)
            return out
        }

        fun clearLogs() = logQueue.clear()

        fun pushLog(msg: String) {
            if (logQueue.size > 800) repeat(200) { logQueue.poll() ?: return }
            logQueue.add(msg)
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var readerJob: Job? = null

    private val dnsServers = listOf("8.8.8.8", "8.8.4.4")

    private val FG_CHANNEL = "VPN_IDS_FG"
    private val ALERT_CHANNEL = "VPN_IDS_ALERT"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {

        when (intent?.action) {

            "STOP" -> {
                stopVpnSafely()
                stopSelf()
                return START_NOT_STICKY
            }

            "DEMO_C2" -> {
                triggerDemoC2()
                return START_NOT_STICKY
            }
        }

        // ===== NORMAL START VPN =====
        ensureChannels()

        try {
            val notif = createForegroundNotification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    1,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(1, notif)
            }
        } catch (e: Exception) {
            pushLog("ALERT startForeground failed: $e")
        }

        startVpnSafely()
        return START_STICKY
    }


    private fun stopVpnSafely() {
        try {
            readerJob?.cancel()
            readerJob = null
        } catch (_: Exception) {}

        try {
            tun?.close()
            tun = null
        } catch (_: Exception) {}

        try { scope.coroutineContext.cancelChildren() } catch (_: Exception) {}

        isRunning = false
        pushLog("INFO VPN stopped safely")
    }

    override fun onRevoke() {
        stopVpnSafely()
        pushLog("ALERT VPN revoked by system")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpnSafely()
        super.onDestroy()
    }

    private fun startVpnSafely() {
        if (tun != null) {
            isRunning = true
            return
        }

        try {
            val builder = Builder()
                .setSession("VPN IDS Lite")
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)

            // ✅ DNS-only VPN: chỉ route DNS servers vào VPN
            dnsServers.forEach {
                builder.addRoute(it, 32)
                builder.addDnsServer(it)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                builder.allowFamily(android.system.OsConstants.AF_INET)
            }

            tun = builder.establish()
            if (tun == null) {
                pushLog("ALERT VPN establish failed (tun=null)")
                isRunning = false
                stopSelf()
                return
            }

            isRunning = true
            pushLog("INFO VPN started (DNS-only proxy)")
            startDnsProxyLoop()
        } catch (e: Exception) {
            pushLog("ALERT VPN start failed: $e")
            isRunning = false
            stopSelf()
        }
    }

    /**
     * ✅ DNS proxy loop:
     * - nhận DNS query từ TUN
     * - forward ra DNS thật bằng UDP socket (protect để không loop)
     * - nhận response và build packet trả về TUN
     */
    private fun startDnsProxyLoop() {
        val pfd = tun ?: return
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)

        val dnsSocket = DatagramSocket()
        protect(dnsSocket) // 🔥 cực quan trọng

        readerJob = scope.launch {
            val buf = ByteArray(32767)

            while (isActive && isRunning) {
                try {
                    val len = input.read(buf)
                    if (len <= 0) continue

                    val parsed = parseIpv4Udp(buf, len) ?: continue

                    // Chỉ xử lý UDP/53
                    if (parsed.dstPort != 53) continue

                    // IDS analyze (domain)
                    val domain = DnsParser.parseDomainFromUdpPayload(parsed.payload)
                    if (domain != null) {
                        val lines = RuleEngine.analyzeDns(domain, parsed.srcIp, parsed.dstIp, System.currentTimeMillis())
                        for (line in lines) {
                            pushLog(line)
                            if (line.contains("ALERT")) notifyAlert(line)
                        }
                    }

                    // Forward DNS -> DNS server thật (dstIp chính là 8.8.8.8/8.8.4.4)
                    val dstAddr = InetAddress.getByName(parsed.dstIp)

                    dnsSocket.send(
                        DatagramPacket(parsed.payload, parsed.payload.size, dstAddr, 53)
                    )

                    dnsSocket.soTimeout = 2000
                    val respBuf = ByteArray(4096)
                    val resp = DatagramPacket(respBuf, respBuf.size)
                    dnsSocket.receive(resp)

                    val dnsResp = resp.data.copyOf(resp.length)

                    // Build UDP IPv4 response về client (srcIp của query)
                    val packetBack = PacketBuilder.buildUdpIpv4Packet(
                        srcIp = parsed.dstIp,      // DNS server
                        dstIp = parsed.srcIp,      // client
                        srcPort = 53,
                        dstPort = parsed.srcPort,
                        udpPayload = dnsResp
                    )
                    output.write(packetBack)
                    output.flush()

                } catch (e: Exception) {
                    pushLog("WARN DNS proxy error: ${e.javaClass.simpleName}")
                    delay(100)
                }
            }

            try { dnsSocket.close() } catch (_: Exception) {}
        }
    }

    private data class UdpParsed(
        val srcIp: String,
        val dstIp: String,
        val srcPort: Int,
        val dstPort: Int,
        val payload: ByteArray
    )

    private fun parseIpv4Udp(pkt: ByteArray, len: Int): UdpParsed? {
        if (len < 28) return null

        val vihl = pkt[0].toInt() and 0xFF
        val version = vihl ushr 4
        if (version != 4) return null

        val ihl = (vihl and 0x0F) * 4
        if (ihl < 20 || len < ihl + 8) return null

        val proto = pkt[9].toInt() and 0xFF
        if (proto != 17) return null // UDP

        fun ipAt(off: Int): String =
            "${pkt[off].toInt() and 0xFF}.${pkt[off + 1].toInt() and 0xFF}.${pkt[off + 2].toInt() and 0xFF}.${pkt[off + 3].toInt() and 0xFF}"

        val srcIp = ipAt(12)
        val dstIp = ipAt(16)

        val udpOff = ihl
        val srcPort = ((pkt[udpOff].toInt() and 0xFF) shl 8) or (pkt[udpOff + 1].toInt() and 0xFF)
        val dstPort = ((pkt[udpOff + 2].toInt() and 0xFF) shl 8) or (pkt[udpOff + 3].toInt() and 0xFF)
        val udpLen  = ((pkt[udpOff + 4].toInt() and 0xFF) shl 8) or (pkt[udpOff + 5].toInt() and 0xFF)

        val payloadOff = udpOff + 8
        val payloadLen = udpLen - 8
        if (payloadLen <= 0 || payloadOff + payloadLen > len) return null

        val payload = pkt.copyOfRange(payloadOff, payloadOff + payloadLen)
        return UdpParsed(srcIp, dstIp, srcPort, dstPort, payload)
    }

    private fun notifyAlert(msg: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val n = NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("VPN IDS Alert")
                .setContentText(msg.take(120))
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() % 100000).toInt(), n)
        } catch (_: Exception) {}
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)

            nm.createNotificationChannel(
                NotificationChannel(
                    FG_CHANNEL,
                    "VPN IDS",
                    NotificationManager.IMPORTANCE_LOW
                )
            )

            nm.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL,
                    "IDS Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
    }
    
    fun triggerDemoC2() {
        scope.launch {
            val root = "evil-test.xyz"
            repeat(8) {
                val sub = (1..14)
                    .map { ('a'..'z').random() }
                    .joinToString("")
                val domain = "$sub.$root"

                val logs = RuleEngine.analyzeDns(
                    domain = domain,
                    srcIp = "10.0.0.2",
                    dstIp = "8.8.8.8",
                    now = System.currentTimeMillis()
                )

                for (l in logs) {
                    pushLog("[DEMO] $l")
                    if (l.contains("ALERT")) notifyAlert(l)
                }
                delay(7000) // interval cố định
            }
        }
    }


    private fun createForegroundNotification(): Notification {
        return NotificationCompat.Builder(this, FG_CHANNEL)
            .setContentTitle("VPN IDS Lite")
            .setContentText("VPN IDS is running (DNS proxy monitor)")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()
    }
}
