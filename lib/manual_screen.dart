import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'platform_api.dart';

/// The Stage 1 manual UI: Pairing / Probe / Agent / AI Settings.
///
/// This is the same screen Stage 1 shipped with, reached from
/// "Manual setup (advanced)". Every Stage 1 control, the handoff dialog and the
/// `SHELL_CONNECTED` display are preserved unchanged.
class ManualScreen extends StatefulWidget {
  const ManualScreen({
    super.key,
    required this.platform,
    required this.session,
  });

  final PlatformApi platform;
  final AdbSession session;

  @override
  State<ManualScreen> createState() => _ManualScreenState();
}

class _ManualScreenState extends State<ManualScreen>
    with WidgetsBindingObserver {
  PlatformApi get platform => widget.platform;
  AdbSession get adb => widget.session;

  StreamSubscription<dynamic>? events;
  final host = TextEditingController();
  final pairPort = TextEditingController();
  final code = TextEditingController();
  final connectPort = TextEditingController();
  final task = TextEditingController();

  /// The only AI setting the user supplies. Endpoint and model are fixed in
  /// Kotlin (AiSettingsStore.ENDPOINT / MODEL).
  final key = TextEditingController();
  final lines = <String>[];
  bool busy = false;
  bool consent = false;
  bool resumed = true;
  bool handoffVisible = false;
  Map<String, dynamic>? pendingHandoff;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    // Prefill whatever a failed auto-pair attempt detected. The pairing code is
    // intentionally never prefilled: it is single-use and must be re-read.
    host.text = adb.manualHost ?? '';
    pairPort.text = adb.manualPairingPort?.toString() ?? '';
    connectPort.text = adb.manualConnectionPort?.toString() ?? '';
    events = PlatformApi.events.receiveBroadcastStream().listen((
      dynamic event,
    ) {
      final value = Map<String, dynamic>.from(event as Map);
      if (value['type'] == 'log') {
        final line = value['line'] as String;
        if (line == 'SERVICE_STOPPED' || line == 'ACCESSIBILITY_REVOKED') {
          consent = false;
        }
        if (line == 'HANDOFF_CONTINUED' || line == 'HANDOFF_CANCELLED') {
          pendingHandoff = null;
        }
        append(line);
      } else if (value['type'] == 'handoff') {
        pendingHandoff = value;
        if (resumed) unawaited(showHandoff(value));
      }
    }, onError: (Object error) => append('PLATFORM_ERROR: $error'));
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    resumed = state == AppLifecycleState.resumed;
  }

  void append(String line) {
    if (!mounted) return;
    setState(() {
      lines.add(line);
      if (lines.length > 600) lines.removeAt(0);
    });
  }

  Future<void> run(Future<void> Function() action) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      await action();
    } catch (error) {
      append('ERROR: $error');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<bool> requireConsent() async {
    if (consent) return true;
    final accepted = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Ambient consent'),
        content: const Text(
          'Ambient creates a separate display and opens a bank app. Accessibility can read app controls and enter text. Pairing connects this app to your phone’s adbd. With a configured AI key, your task and normalized bank screen go to that endpoint. PIN/password/OTP and payment confirmation stay with you. You can stop and revoke access at any time.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('I consent'),
          ),
        ],
      ),
    );
    consent = accepted == true;
    return consent;
  }

  Future<void> native(String method, [Map<String, Object?>? args]) async {
    if (!await requireConsent()) return;
    final result = await platform.call<dynamic>(method, args);
    if (result is String) append(result);
    if (result is Map && result['package'] != null) {
      append('PACKAGE=${result['package']} DISPLAY_ID=${result['displayId']}');
    }
  }

  Future<void> showHandoff(Map<String, dynamic> handoff) async {
    if (!mounted || handoffVisible || handoff['token'] is! String) return;
    handoffVisible = true;
    try {
      final choice = await showDialog<String>(
        context: context,
        barrierDismissible: false,
        builder: (context) => AlertDialog(
          title: const Text('Your action is required'),
          content: Text(
            '${handoff['reason']}\nComplete the step in the bank yourself. Continue only observes again.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, 'open'),
              child: const Text('Open bank'),
            ),
            TextButton(
              onPressed: () => Navigator.pop(context, 'cancel'),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, 'continue'),
              child: const Text('Continue'),
            ),
          ],
        ),
      );
      if (choice == 'open') {
        await platform.call<void>('handoff.openBank', {
          'package': handoff['package'],
        });
      } else {
        await platform.call<void>(
          choice == 'continue' ? 'agent.resume' : 'agent.cancel',
          {'token': handoff['token']},
        );
      }
    } catch (error) {
      append('HANDOFF_ERROR: $error');
    } finally {
      handoffVisible = false;
    }
  }

  Widget field(
    TextEditingController controller,
    String label, {
    bool secret = false,
    bool numeric = false,
  }) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: TextField(
      controller: controller,
      obscureText: secret,
      autocorrect: false,
      enableSuggestions: false,
      keyboardType: numeric ? TextInputType.number : TextInputType.text,
      decoration: InputDecoration(
        labelText: label,
        border: const OutlineInputBorder(),
      ),
    ),
  );
  Widget button(String label, Future<void> Function() action) => OutlinedButton(
    onPressed: busy ? null : () => run(action),
    child: Text(label),
  );
  Widget page(List<Widget> children) =>
      ListView(padding: const EdgeInsets.all(16), children: children);

  @override
  Widget build(BuildContext context) => DefaultTabController(
    length: 4,
    child: Scaffold(
      appBar: AppBar(
        title: const Text('Ambient Android'),
        bottom: const TabBar(
          isScrollable: true,
          tabs: [
            Tab(text: 'Pairing'),
            Tab(text: 'Probe'),
            Tab(text: 'Agent'),
            Tab(text: 'AI Settings'),
          ],
        ),
      ),
      body: Column(
        children: [
          ListTile(
            title: Text(
              adb.connected ? 'SHELL_CONNECTED=true' : 'SHELL_CONNECTED=false',
            ),
            subtitle: Text(
              busy
                  ? 'Working…'
                  : 'On-device flutter_adb • No computer or adb executable',
            ),
            trailing: TextButton(
              onPressed: () async {
                try {
                  await adb.disconnect();
                } catch (error) {
                  append('DISCONNECT_FAILED: $error');
                }
                try {
                  await platform.call<void>('service.stop');
                  append('SESSION_STOPPED');
                } catch (error) {
                  append('STOP_FAILED: $error');
                } finally {
                  consent = false;
                }
              },
              child: const Text('Stop'),
            ),
          ),
          Expanded(
            child: TabBarView(
              children: [
                page([
                  const Text(
                    'Enable Developer options, Wireless debugging, and “Pair device with pairing code”. Enter the phone’s IP and both ports; the pairing and connection ports differ.',
                  ),
                  button('Open Developer Options', () async {
                    await platform.call<void>('developer.open');
                  }),
                  field(host, 'Phone IP address'),
                  field(pairPort, 'Pairing port', numeric: true),
                  field(
                    code,
                    'Six-digit pairing code',
                    secret: true,
                    numeric: true,
                  ),
                  field(
                    connectPort,
                    'Connection port (IP address & Port)',
                    numeric: true,
                  ),
                  button('Pair & connect on this phone', () async {
                    if (await requireConsent()) {
                      await adb.pairAndConnect(
                        host.text.trim(),
                        int.tryParse(pairPort.text) ?? 0,
                        code.text,
                        int.tryParse(connectPort.text) ?? 0,
                      );
                    }
                  }),
                  button('Already paired? Connect', () async {
                    if (await requireConsent()) {
                      await adb.connect(
                        host.text.trim(),
                        int.tryParse(connectPort.text) ?? 0,
                      );
                    }
                  }),
                ]),
                page([
                  button('Enable Accessibility', () async {
                    await platform.call<void>('accessibility.open');
                  }),
                  button('Allow notifications', () async {
                    append('NOTIFICATIONS=${await platform.notifications()}');
                  }),
                  button('Create Display', () => native('probe.create')),
                  button('Launch Bank App', () => native('probe.launch')),
                  button('Run Probe', () async {
                    setState(lines.clear);
                    await native('probe.run');
                  }),
                  button('Tap Center', () => native('probe.tap')),
                  button('Release Display', () => native('probe.release')),
                ]),
                page([
                  const Text(
                    'Accessibility and notification permission are required. PIN/OTP/password and payment confirmation always pause for you.',
                  ),
                  button('Start Ambient Service', () async {
                    if (await platform.notifications()) {
                      await native('service.start');
                    }
                  }),
                  button('Stop Ambient Service', () async {
                    await platform.call<void>('service.stop');
                  }),
                  field(task, 'Agent task — never include PIN/password/OTP'),
                  button('Run Agent Task', () async {
                    if (await platform.notifications()) {
                      await native('agent.run', {'task': task.text.trim()});
                    }
                  }),
                  button('Review pending handoff', () async {
                    if (pendingHandoff != null) {
                      await showHandoff(pendingHandoff!);
                    }
                  }),
                ]),
                page([
                  const Text(
                    'Paste your OpenAI API key. Leave it empty to use the offline '
                    'step-by-step planner (PLANNER=STUB), which walks the bank '
                    'screen with no network call.\n\n'
                    'The endpoint and model are fixed by the app, so there is '
                    'nothing else to configure. The key is encrypted with the '
                    'Android Keystore and never leaves the phone except to OpenAI.',
                  ),
                  const SizedBox(height: 8),
                  field(
                    key,
                    'OpenAI API key — empty = offline stub',
                    secret: true,
                  ),
                  button('Load saved key', () async {
                    final cfg = await platform.call<Map<dynamic, dynamic>>(
                      'ai.read',
                    );
                    key.text = (cfg?['key'] as String?) ?? '';
                    append(
                      key.text.isEmpty
                          ? 'PLANNER=STUB (no key saved)'
                          : 'PLANNER=LIVE (key loaded)',
                    );
                  }),
                  button('Save API key', () async {
                    // Only the key is sent: the endpoint and model are app constants.
                    await platform.call<void>('ai.save', {'key': key.text});
                    append(key.text.isEmpty ? 'PLANNER=STUB' : 'PLANNER=LIVE');
                  }),
                  button('Clear API key (back to stub)', () async {
                    key.clear();
                    await platform.call<void>('ai.save', {'key': ''});
                    append('PLANNER=STUB');
                  }),
                ]),
              ],
            ),
          ),
          const Divider(height: 1),
          SizedBox(
            height: 160,
            child: SingleChildScrollView(
              padding: const EdgeInsets.all(12),
              child: SelectableText(
                lines.join('\n'),
                style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
              ),
            ),
          ),
        ],
      ),
    ),
  );
  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    events?.cancel();
    for (final controller in [host, pairPort, code, connectPort, task, key]) {
      controller.dispose();
    }
    super.dispose();
  }
}
