import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

void main() => runApp(const App());

class App extends StatelessWidget {
  const App({super.key});
  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      theme: ThemeData.dark(useMaterial3: true),
      home: const Home(),
    );
  }
}

class Home extends StatefulWidget {
  const Home({super.key});
  @override
  State<Home> createState() => _HomeState();
}

class _HomeState extends State<Home> {
  // MUST match MainActivity.kt
  static const MethodChannel _method = MethodChannel('vpn_ids/control');

  bool _running = false;

  final List<_LogItem> _logs = [];
  final List<_LogItem> _alerts = [];

  Timer? _pollTimer;

  Map<String, dynamic> _net = {
    "type": "-",
    "ssid": "-",
    "ip": "-",
    "gateway": "-",
    "dns": "-",
    "signal": "-",
    "linkSpeed": "-",
  };

  Map<String, dynamic> _traffic = {
    "downKbps": 0.0,
    "upKbps": 0.0,
    "rxTotal": 0,
    "txTotal": 0,
  };

  int _lastRx = 0;
  int _lastTx = 0;
  DateTime _lastTrafficTs = DateTime.now();

  bool _speedTesting = false;
  String _speedResult = "";

  @override
  void initState() {
    super.initState();
    // cache snapshot (best effort) before any VPN action
    _method.invokeMethod('cacheNetworkInfo');
    _startPolling();
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    super.dispose();
  }

  void _startPolling() {
    _pollTimer?.cancel();
    _pollTimer = Timer.periodic(const Duration(seconds: 1), (_) async {
      await _pollStatus();
      await _pollNetwork();
      await _pollTraffic();
      await _pollLogs();
    });
  }

  Future<void> _pollStatus() async {
    try {
      final bool running = (await _method.invokeMethod('getStatus')) == true;
      if (running != _running) setState(() => _running = running);
    } catch (_) {}
  }

  Future<void> _pollNetwork() async {
    try {
      final res = await _method.invokeMethod('getNetworkInfo');
      if (res is Map) {
        setState(() => _net = Map<String, dynamic>.from(res));
      }
    } catch (_) {}
  }

  Future<void> _pollTraffic() async {
    try {
      final res = await _method.invokeMethod('getTraffic');
      if (res is Map) {
        final m = Map<String, dynamic>.from(res);
        final int rx = (m["rx"] as num?)?.toInt() ?? 0;
        final int tx = (m["tx"] as num?)?.toInt() ?? 0;

        final now = DateTime.now();
        final dt = now.difference(_lastTrafficTs).inMilliseconds;
        if (dt > 0) {
          final drx = rx - _lastRx;
          final dtx = tx - _lastTx;

          // bits/ms = Kbps
          final downKbps = (drx * 8.0) / dt;
          final upKbps = (dtx * 8.0) / dt;

          setState(() {
            _traffic = {
              "downKbps": downKbps,
              "upKbps": upKbps,
              "rxTotal": rx,
              "txTotal": tx,
            };
          });

          _lastRx = rx;
          _lastTx = tx;
          _lastTrafficTs = now;
        } else {
          _lastRx = rx;
          _lastTx = tx;
        }
      }
    } catch (_) {}
  }

  Future<void> _pollLogs() async {
    try {
      final res = await _method.invokeMethod('pullLogs'); // returns List<String>
      if (res is List) {
        final items = res.map((e) => e.toString()).where((s) => s.trim().isNotEmpty);
        if (items.isEmpty) return;

        setState(() {
          for (final msg in items) {
            final item = _LogItem(DateTime.now(), msg);
            _logs.insert(0, item);
            if (msg.contains("ALERT")) _alerts.insert(0, item);
          }
          if (_logs.length > 500) _logs.removeRange(500, _logs.length);
          if (_alerts.length > 200) _alerts.removeRange(200, _alerts.length);
        });
      }
    } catch (_) {}
  }

  Future<void> _startVpn() async {
    try {
      await _method.invokeMethod('cacheNetworkInfo'); // snapshot right before start
      await _method.invokeMethod('startVpn');
    } catch (e) {
      _toast("Start VPN failed: $e");
    }
  }

  Future<void> _stopVpn() async {
    try {
      await _method.invokeMethod('stopVpn');
      // optimistic UI update; real status will sync via polling
      setState(() => _running = false);
    } catch (e) {
      _toast("Stop VPN failed: $e");
    }
  }

  Future<void> _clearLog() async {
    setState(() {
      _logs.clear();
      _alerts.clear();
      _speedResult = "";
    });
    try {
      await _method.invokeMethod('clearLogs');
    } catch (_) {}
  }

  void _openAlertCenter() {
    showModalBottomSheet(
      context: context,
      backgroundColor: const Color(0xFF121217),
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      builder: (_) {
        return SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 16),
            child: Column(
              children: [
                Row(
                  children: [
                    const Icon(Icons.notifications_active_outlined),
                    const SizedBox(width: 10),
                    const Text("Alert Center", style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700)),
                    const Spacer(),
                    TextButton(
                      onPressed: () async {
                        await _method.invokeMethod('openSystemNotifications');
                      },
                      child: const Text("System"),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                Expanded(
                  child: _alerts.isEmpty
                      ? const Center(child: Text("No alerts yet"))
                      : ListView.separated(
                          itemCount: _alerts.length,
                          separatorBuilder: (_, __) => const Divider(height: 1),
                          itemBuilder: (_, i) {
                            final a = _alerts[i];
                            return ListTile(
                              leading: const Icon(Icons.warning_amber_rounded),
                              title: Text(a.msg, maxLines: 3, overflow: TextOverflow.ellipsis),
                              subtitle: Text(_fmtTime(a.ts)),
                            );
                          },
                        ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }

  Future<void> _demoC2() async {
    try {
      _toast("Triggering DEMO C2 beacon...");

      await _method.invokeMethod("demoC2");

      setState(() {
        _logs.insert(
          0,
          _LogItem(DateTime.now(), "[DEMO] C2 beacon triggered"),
        );
      });
    } catch (e) {
      _toast("DEMO C2 failed: $e");
    }
  }

  Future<void> _testSpeed() async {
    if (_speedTesting) return;
    setState(() {
      _speedTesting = true;
      _speedResult = "Running speed test...";
    });

    try {
      // 1) Latency: TCP connect
      final swPing = Stopwatch()..start();
      final socket =
          await Socket.connect("1.1.1.1", 443, timeout: const Duration(seconds: 3));
      socket.destroy();
      swPing.stop();
      final pingMs = swPing.elapsedMilliseconds;

      // 2) Download: Cloudflare endpoint (stable cert)
      final url = Uri.parse("https://speed.cloudflare.com/__down?bytes=1000000");
      final client = HttpClient()
        ..connectionTimeout = const Duration(seconds: 5);

      final swDown = Stopwatch()..start();
      final req = await client.getUrl(url);
      req.headers.set(HttpHeaders.userAgentHeader, "VPN-IDS-Lite/1.0");
      final resp = await req.close().timeout(const Duration(seconds: 8));

      int bytes = 0;
      await for (final chunk in resp) {
        bytes += chunk.length;
        if (bytes >= 1000000) break;
      }
      swDown.stop();
      client.close(force: true);

      final ms = swDown.elapsedMilliseconds == 0 ? 1 : swDown.elapsedMilliseconds;
      final downMbps = ((bytes * 8.0) / ms) / 1000.0;

      final msg =
          "SPEEDTEST ✅ ping=${pingMs}ms | down=${downMbps.toStringAsFixed(1)} Mbps";
      setState(() {
        _speedResult = msg;
        _logs.insert(0, _LogItem(DateTime.now(), msg));
      });
    } on HandshakeException catch (e) {
      setState(() {
        _speedResult =
            "SPEEDTEST ❌ SSL Handshake failed.\n"
            "👉 Hãy bật 'Ngày & giờ tự động' và thử lại / đổi sang Wi-Fi khác.\n"
            "Chi tiết: $e";
      });
    } catch (e) {
      setState(() {
        _speedResult = "SPEEDTEST ❌ $e";
      });
    } finally {
      setState(() => _speedTesting = false);
    }
  }

  void _toast(String s) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(s)));
  }

  @override
  Widget build(BuildContext context) {
    final statusTitle = _running ? "IDS is running" : "IDS is stopped";
    final statusSub = _running ? "DNS-only VPN + SOC rules enabled" : "Tap START to enable VPN IDS";
    final statusChip = _running ? "RUNNING" : "STOPPED";

    return Scaffold(
      appBar: AppBar(
        title: const Text("VPN IDS Lite"),
        actions: [
          IconButton(
            onPressed: _openAlertCenter,
            icon: Stack(
              children: [
                const Icon(Icons.notifications_none_rounded),
                if (_alerts.isNotEmpty)
                  Positioned(
                    right: 0,
                    top: 0,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 2),
                      decoration: BoxDecoration(color: Colors.red, borderRadius: BorderRadius.circular(12)),
                      child: Text("${_alerts.length}", style: const TextStyle(fontSize: 10)),
                    ),
                  ),
              ],
            ),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(14, 12, 14, 14),
        children: [
          _StatusCard(title: statusTitle, subtitle: statusSub, chip: statusChip, running: _running),
          const SizedBox(height: 12),

          _InfoCard(
            title: "Network Info",
            icon: Icons.wifi_tethering_rounded,
            rows: [
              _kv("Type", "${_net["type"]}"),
              _kv("SSID", "${_net["ssid"]}"),
              _kv("IP", "${_net["ip"]}"),
              _kv("Gateway", "${_net["gateway"]}"),
              _kv("DNS", "${_net["dns"]}"),
              _kv("Signal", "${_net["signal"]}"),
              _kv("LinkSpeed", "${_net["linkSpeed"]}"),
            ],
          ),
          const SizedBox(height: 12),

          _InfoCard(
            title: "Traffic Monitor",
            icon: Icons.query_stats_rounded,
            rows: [
              _kv("↓ Down", "${(_traffic["downKbps"] as num).toStringAsFixed(1)} Kbps"),
              _kv("↑ Up", "${(_traffic["upKbps"] as num).toStringAsFixed(1)} Kbps"),
              _kv("Total RX", "${_traffic["rxTotal"]}"),
              _kv("Total TX", "${_traffic["txTotal"]}"),
            ],
          ),
          const SizedBox(height: 12),

          _ActionsCard(
            running: _running,
            onStart: _startVpn,
            onStop: _stopVpn,
            onClear: _clearLog,
            onSpeed: _testSpeed,
            onDemoC2: _demoC2,
            speedTesting: _speedTesting,
          ),
          const SizedBox(height: 12),

          _LogCard(
            title: "SOC Log Stream",
            icon: Icons.receipt_long_rounded,
            logs: _logs,
          ),
          if (_speedResult.isNotEmpty) ...[
            const SizedBox(height: 10),
            Text(_speedResult, style: const TextStyle(color: Colors.white70)),
          ],
        ],
      ),
    );
  }

  static MapEntry<String, String> _kv(String k, String v) => MapEntry(k, v);

  static String _fmtTime(DateTime t) {
    final hh = t.hour.toString().padLeft(2, '0');
    final mm = t.minute.toString().padLeft(2, '0');
    final ss = t.second.toString().padLeft(2, '0');
    return "$hh:$mm:$ss";
  }
}

class _LogItem {
  final DateTime ts;
  final String msg;
  _LogItem(this.ts, this.msg);
}

class _StatusCard extends StatelessWidget {
  final String title;
  final String subtitle;
  final String chip;
  final bool running;
  const _StatusCard({
    required this.title,
    required this.subtitle,
    required this.chip,
    required this.running,
  });

  @override
  Widget build(BuildContext context) {
    return _GlassCard(
      child: Row(
        children: [
          Icon(running ? Icons.shield_rounded : Icons.shield_outlined, size: 40),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(title, style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w800)),
              const SizedBox(height: 4),
              Text(subtitle, style: const TextStyle(color: Colors.white70)),
            ]),
          ),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(14),
              border: Border.all(color: Colors.white24),
            ),
            child: Text(chip, style: const TextStyle(fontWeight: FontWeight.w700)),
          ),
        ],
      ),
    );
  }
}

class _ActionsCard extends StatelessWidget {
  final bool running;
  final VoidCallback onStart;
  final VoidCallback onStop;
  final VoidCallback onClear;
  final VoidCallback onSpeed;
  final VoidCallback onDemoC2;
  final bool speedTesting;

  const _ActionsCard({
    required this.running,
    required this.onStart,
    required this.onStop,
    required this.onClear,
    required this.onDemoC2,
    required this.onSpeed,
    
    required this.speedTesting,
  });

  @override
  Widget build(BuildContext context) {
    return _GlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Row(
            children: [
              Icon(Icons.settings_rounded),
              SizedBox(width: 10),
              Text("Actions", style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: ElevatedButton.icon(
                  onPressed: running ? null : onStart,
                  icon: const Icon(Icons.play_arrow_rounded),
                  label: const Text("START VPN"),
                  style: ElevatedButton.styleFrom(
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                  ),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: running ? onStop : null,
                  icon: const Icon(Icons.stop_rounded),
                  label: const Text("STOP"),
                  style: OutlinedButton.styleFrom(
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                  ),
                ),
              ),
            ],
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: speedTesting ? null : onSpeed,
                  icon: const Icon(Icons.speed_rounded),
                  label: Text(speedTesting ? "TESTING..." : "TEST SPEED"),
                  style: OutlinedButton.styleFrom(
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                  ),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: onClear,
                  icon: const Icon(Icons.delete_outline_rounded),
                  label: const Text("CLEAR LOG"),
                  style: OutlinedButton.styleFrom(
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                  ),
                ),
              ),
              Expanded(
                child: ElevatedButton.icon(
                  onPressed: onDemoC2,
                  icon: const Icon(Icons.bug_report_rounded),
                  label: const Text("DEMO C2"),
                  style: ElevatedButton.styleFrom(
                    backgroundColor: Colors.redAccent,
                    padding: const EdgeInsets.symmetric(vertical: 14),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(16),
                    ),
                  ),
                ),
              ),
            ],
          )
        ],
      ),
    );
  }
}

class _LogCard extends StatelessWidget {
  final String title;
  final IconData icon;
  final List<_LogItem> logs;

  const _LogCard({required this.title, required this.icon, required this.logs});

  @override
  Widget build(BuildContext context) {
    return _GlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Icon(icon),
            const SizedBox(width: 10),
            Text(title, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
          ]),
          const SizedBox(height: 10),
          const Divider(height: 1),
          const SizedBox(height: 8),
          SizedBox(
            height: 360,
            child: logs.isEmpty
                ? const Center(child: Text("No logs yet"))
                : ListView.separated(
                    itemCount: logs.length,
                    separatorBuilder: (_, __) => const Divider(height: 1),
                    itemBuilder: (_, i) {
                      final item = logs[i];
                      final isAlert = item.msg.contains("ALERT");
                      return ListTile(
                        dense: true,
                        leading: Icon(isAlert ? Icons.warning_amber_rounded : Icons.info_outline_rounded),
                        title: Text(
                          item.msg,
                          maxLines: 3,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontWeight: isAlert ? FontWeight.w700 : FontWeight.w400),
                        ),
                        subtitle: Text(_HomeState._fmtTime(item.ts)),
                      );
                    },
                  ),
          ),
        ],
      ),
    );
  }
}

class _InfoCard extends StatelessWidget {
  final String title;
  final IconData icon;
  final List<MapEntry<String, String>> rows;
  const _InfoCard({required this.title, required this.icon, required this.rows});

  @override
  Widget build(BuildContext context) {
    return _GlassCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Icon(icon),
            const SizedBox(width: 10),
            Text(title, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
          ]),
          const SizedBox(height: 10),
          ...rows.map((e) => Padding(
                padding: const EdgeInsets.symmetric(vertical: 4),
                child: Row(
                  children: [
                    SizedBox(width: 90, child: Text(e.key, style: const TextStyle(color: Colors.white70))),
                    const SizedBox(width: 8),
                    Expanded(child: Text(e.value, style: const TextStyle(fontWeight: FontWeight.w600))),
                  ],
                ),
              )),
        ],
      ),
    );
  }
}

class _GlassCard extends StatelessWidget {
  final Widget child;
  const _GlassCard({required this.child});

  @override
  Widget build(BuildContext context) {
    return Container(
      decoration: BoxDecoration(
        color: const Color(0xFF17171D).withOpacity(0.92),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: Colors.white10),
        boxShadow: const [
          BoxShadow(blurRadius: 18, spreadRadius: 0, offset: Offset(0, 8), color: Colors.black45),
        ],
      ),
      padding: const EdgeInsets.all(14),
      child: child,
    );
  }
}


