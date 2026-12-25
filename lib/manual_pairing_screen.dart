import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'pairing_inputs.dart';

/// The shortest possible manual pairing flow.
///
/// Built in response to a real failed test: the tester was shown four text
/// fields at once, put the connection port in the pairing port field, and got
/// "Broken pipe" with no explanation. This screen instead shows **one action at
/// a time**, validates immediately, auto-fills the IP, and counts the 60-second
/// pairing window down so the code is not typed after it has expired.
class ManualPairingScreen extends StatefulWidget {
  const ManualPairingScreen({
    super.key,
    required this.session,
    this.onOpenWirelessDebugging,
    this.onOpenAdvanced,
    this.initialHost,
  });

  final AdbSession session;

  /// Opens the Wireless debugging settings page on the device.
  final Future<void> Function()? onOpenWirelessDebugging;

  /// Opens the full Stage 1 screen (Probe, Agent, AI Settings).
  final VoidCallback? onOpenAdvanced;

  /// Host recovered by the auto-pair attempt, if any.
  final String? initialHost;

  @override
  State<ManualPairingScreen> createState() => _ManualPairingScreenState();
}

class _ManualPairingScreenState extends State<ManualPairingScreen> {
  final host = TextEditingController();
  final pairingPort = TextEditingController();
  final code = TextEditingController();
  final connectionPort = TextEditingController();

  int step = 1;
  bool busy = false;
  String? error;
  String? hint;
  final lines = <String>[];

  /// The pairing popup stays valid for about a minute.
  static const pairingWindowSeconds = 60;
  int secondsLeft = pairingWindowSeconds;
  Timer? ticker;
  bool expired = false;

  @override
  void initState() {
    super.initState();
    // Fresh state only. A port from a previous attempt is never carried over:
    // stale ports are the documented cause of the broken-pipe failure.
    host.text = widget.initialHost ?? '';
  }

  @override
  void dispose() {
    ticker?.cancel();
    for (final controller in [host, pairingPort, code, connectionPort]) {
      controller.dispose();
    }
    super.dispose();
  }

  void startCountdown() {
    ticker?.cancel();
    secondsLeft = pairingWindowSeconds;
    expired = false;
    ticker = Timer.periodic(const Duration(seconds: 1), (timer) {
      if (!mounted) return;
      setState(() {
        secondsLeft--;
        if (secondsLeft <= 0) {
          expired = true;
          timer.cancel();
        }
      });
    });
  }

  /// Clears the single-use values, restarts the 60-second window, and moves on
  /// to the fields.
  ///
  /// Advancing to step 3 is the point: this is called from the step-2 button, so
  /// leaving `step` at 2 would trap the user on the same screen.
  void reopenPairing() {
    pairingPort.clear();
    code.clear();
    connectionPort.clear();
    setState(() {
      error = null;
      hint = null;
      step = 3;
    });
    startCountdown();
  }

  void log(String line) {
    setState(() {
      lines.add(line);
      if (lines.length > 200) lines.removeAt(0);
    });
  }

  PairingValidation get validation => PairingInputs.validate(
    PairingFields(
      host: host.text,
      pairingPort: pairingPort.text,
      code: code.text,
      connectionPort: connectionPort.text,
    ),
  );

  Future<void> pairNow() async {
    final result = validation;
    if (!result.ok) {
      setState(() {
        error = result.message;
        hint = result.hint;
      });
      return;
    }
    setState(() {
      busy = true;
      error = null;
      hint = null;
    });
    final normalisedHost = PairingInputs.normaliseHost(host.text);
    try {
      await widget.session.pairAndConnect(
        normalisedHost,
        PairingInputs.parsePort(pairingPort.text)!,
        code.text.trim(),
        PairingInputs.parsePort(connectionPort.text)!,
      );
      ticker?.cancel();
      log('SHELL_CONNECTED=true');
      if (mounted) setState(() => step = 5);
    } catch (raw) {
      // Surface an instruction the user can act on, not a raw socket error.
      final explained = explainPairingError(raw);
      log('PAIR_FAILED: ${raw.toString().split('\n').first}');
      if (mounted) {
        setState(() {
          error = explained;
          expired = true;
        });
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Widget field(
    TextEditingController controller,
    String label, {
    bool numeric = false,
    bool autofocus = false,
    String? helper,
  }) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: TextField(
      controller: controller,
      autofocus: autofocus,
      keyboardType: numeric ? TextInputType.number : TextInputType.text,
      autocorrect: false,
      enableSuggestions: false,
      decoration: InputDecoration(
        labelText: label,
        helperText: helper,
        border: const OutlineInputBorder(),
      ),
      onChanged: (_) => setState(() {}),
    ),
  );

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(title: const Text('Manual pairing')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (step == 1) ...[
            const Text(
              'Step 1 of 4',
              style: TextStyle(fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 8),
            const Text(
              'Open Wireless debugging on your phone. It lives under Developer '
              'options.',
            ),
            const SizedBox(height: 12),
            FilledButton(
              onPressed: widget.onOpenWirelessDebugging == null
                  ? null
                  : () async {
                      await widget.onOpenWirelessDebugging!();
                      if (mounted) setState(() => step = 2);
                    },
              child: const Text('Open Wireless debugging'),
            ),
            const SizedBox(height: 8),
            OutlinedButton(
              onPressed: () => setState(() => step = 2),
              child: const Text('I have it open — continue'),
            ),
          ],
          if (step == 2) ...[
            const Text(
              'Step 2 of 4',
              style: TextStyle(fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 8),
            const Text(
              'On the Wireless debugging screen, tap "Pair device with pairing '
              'code". A popup opens showing an IP address, a 5-digit pairing '
              'port and a 6-digit code.\n\n'
              'Leave that popup open.',
            ),
            const SizedBox(height: 12),
            FilledButton(
              onPressed: reopenPairing,
              child: const Text('Popup is open — start the 60s timer'),
            ),
          ],
          if (step >= 3 && step <= 4) ...[
            Text(
              'Step 3 of 4 — type the 3 numbers',
              style: theme.textTheme.titleMedium,
            ),
            const SizedBox(height: 8),
            // The countdown exists because the code is only valid briefly.
            Card(
              color: expired
                  ? theme.colorScheme.errorContainer
                  : theme.colorScheme.secondaryContainer,
              child: Padding(
                padding: const EdgeInsets.all(12),
                child: Text(
                  expired
                      ? 'The pairing window has expired. Reopen "Pair device with '
                            'pairing code" to get a new port and code.'
                      : 'Pairing expires in ~$secondsLeft seconds — tap Pair now.',
                  style: const TextStyle(fontWeight: FontWeight.bold),
                ),
              ),
            ),
            const SizedBox(height: 8),
            field(
              host,
              'Phone IP address',
              helper:
                  'Auto-filled when known. No http:// and no port on the end.',
            ),
            field(
              pairingPort,
              'Pairing port (5 digits — from the POPUP)',
              numeric: true,
              autofocus: true,
            ),
            field(
              code,
              'Pairing code (6 digits — from the POPUP)',
              numeric: true,
            ),
            field(
              connectionPort,
              'Connection port (from the MAIN Wireless debugging screen)',
              numeric: true,
              helper: 'This is a DIFFERENT number, not the pairing port.',
            ),
            if (pairingPort.text.isNotEmpty &&
                pairingPort.text.trim() == connectionPort.text.trim())
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 4),
                child: Text(
                  'These two are the same — they must be different numbers.',
                  style: TextStyle(color: theme.colorScheme.error),
                ),
              ),
            const SizedBox(height: 8),
            FilledButton(
              onPressed: busy ? null : pairNow,
              child: Text(busy ? 'Pairing…' : 'Pair & connect'),
            ),
            TextButton(
              onPressed: () => setState(() => step = 2),
              child: const Text('Reopen pairing code (new port + code)'),
            ),
          ],
          if (step == 5) ...[
            const Text(
              'Step 4 of 4',
              style: TextStyle(fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 8),
            Card(
              color: theme.colorScheme.primaryContainer,
              child: const Padding(
                padding: EdgeInsets.all(12),
                child: Text(
                  'Paired and connected. Go back and continue setup.',
                  style: TextStyle(fontWeight: FontWeight.bold),
                ),
              ),
            ),
          ],
          if (error != null) ...[
            const SizedBox(height: 12),
            Card(
              color: theme.colorScheme.errorContainer,
              child: Padding(
                padding: const EdgeInsets.all(12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      error!,
                      style: const TextStyle(fontWeight: FontWeight.bold),
                    ),
                    if (hint != null) ...[
                      const SizedBox(height: 6),
                      Text(hint!),
                    ],
                    if (expired) ...[
                      const SizedBox(height: 8),
                      OutlinedButton(
                        onPressed: reopenPairing,
                        child: const Text('Reopen pairing code (fresh port)'),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ],
          if (lines.isNotEmpty) ...[
            const Divider(height: 24),
            SelectableText(
              lines.join('\n'),
              style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
            ),
          ],
          if (widget.onOpenAdvanced != null) ...[
            const Divider(height: 24),
            TextButton(
              onPressed: widget.onOpenAdvanced,
              child: const Text('Advanced (Probe, Agent, AI settings)'),
            ),
          ],
        ],
      ),
    );
  }
}
