package com.example.app_android

import android.app.Activity
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import com.example.app_android.vpn.IdsVpnService
import com.example.app_android.network.NetworkInfoHelper

class MainActivity : FlutterActivity() {

    private val CHANNEL = "vpn_ids/control"
    private val VPN_REQUEST = 100

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {

                    "cacheNetworkInfo" -> {
                        val info = NetworkInfoHelper.getNetworkInfo(this)
                        val prefs = getSharedPreferences("net_cache", MODE_PRIVATE)
                        prefs.edit().apply {
                            info.forEach { (k, v) -> putString(k, v) }
                            apply()
                        }
                        result.success(info)
                    }

                    "getNetworkInfo" -> {
                        val prefs = getSharedPreferences("net_cache", MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "type" to prefs.getString("type", "-"),
                                "ssid" to prefs.getString("ssid", "-"),
                                "ip" to prefs.getString("ip", "-"),
                                "gateway" to prefs.getString("gateway", "-"),
                                "dns" to prefs.getString("dns", "-"),
                                "signal" to prefs.getString("signal", "-"),
                                "linkSpeed" to prefs.getString("linkSpeed", "-")
                            )
                        )
                    }

                    "startVpn" -> {
                        val intent = VpnService.prepare(this)
                        if (intent != null) {
                            startActivityForResult(intent, VPN_REQUEST)
                            result.success(true)
                        } else {
                            startVpnService()
                            result.success(true)
                        }
                    }

                    "stopVpn" -> {
                        val i = Intent(this, IdsVpnService::class.java).apply { action = "STOP" }
                        startService(i)
                        result.success(true)
                    }

                    "getStatus" -> result.success(IdsVpnService.isRunning)
                    "pullLogs" -> result.success(IdsVpnService.drainLogs())

                    "clearLogs" -> {
                        IdsVpnService.clearLogs()
                        result.success(true)
                    }

                    "getTraffic" -> {
                        result.success(
                            mapOf(
                                "rx" to TrafficStats.getTotalRxBytes(),
                                "tx" to TrafficStats.getTotalTxBytes()
                            )
                        )
                    }
                    
                    "demoC2" -> {
                        val i = Intent(this, IdsVpnService::class.java).apply {
                            action = "DEMO_C2"
                        }
                        startService(i)
                        result.success(true)
                    }

                    "openSystemNotifications" -> {
                        try {
                            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            })
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                        result.success(true)
                    }

                    else -> result.notImplemented()
                }
            }
    }

    private fun startVpnService() {
        val intent = Intent(this, IdsVpnService::class.java).apply { action = "START" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN_REQUEST && resultCode == Activity.RESULT_OK) {
            startVpnService()
        }
    }
}
