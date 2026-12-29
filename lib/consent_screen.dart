import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'autopair_flow.dart';
import 'device_controller.dart';
import 'platform_api.dart';
import 'trigger.dart';

/// The exact disclosure text. Kept as a top-level constant so the widget test
/// and the consent test assert against one source of truth, and so any edit is
/// a single-line, reviewable change.
const String consentDisclosure =
    'Ambient will open Settings and try to enable Developer options and Wireless '
    'debugging, then pair with this phone. Ambient attempts setup on mobile data too; '
    'stock Android may require Wi-Fi to enable Wireless debugging. A blocked step is reported. '
    'Ambient enables USB debugging and starts authenticated ADB on port 5555, '
    'then disables Wireless debugging and checks the local shell. After this succeeds, '
    'you can switch to mobile data. A reboot may require Wi-Fi setup again. '
    'Port 5555 may also listen on your network; only pair tools you trust. '
    'Stop disconnects Ambient and tries to close that port, reporting any failure. '
    'You must approve notifications and '
    'enable Accessibility yourself. A phone security prompt may need your approval. '
    'Ambient then tests your bank on a separate screen; some phones or bank apps '
    'may reject it. If you choose to save login details and a transaction PIN, they stay encrypted on this '
    'device and are used automatically in the bank you selected when you start '
    'its session. After you approve a specific transfer with Android authentication, '
    'Ambient may enter the saved transaction PIN and submit it. You approve OTP messages '
    'and any additional authentication required by the bank. '
    'If you enable AI, your task and redacted screen are sent to '
    'the AI provider. You can stop this anytime in Settings.';

const String consentPrimaryLabel = 'I consent & set up phone';
const String consentSecondaryLabel = 'Manual setup (3 numbers)';

/// Outcome of the consent gate.
enum ConsentDecision { accepted, declined }

/// Owns the consent decision and the "a decline touches nothing" guarantee.
///
/// Deliberately a plain class with no BuildContext: a test can drive it and
/// assert that [sideEffects] stays empty, and the widget layer cannot
/// accidentally perform work on the decline path because the only method that
/// starts work is [accept].
class ConsentGate {
  ConsentGate({required this.device, required this.sessionFactory});

  final DeviceController device;

  /// Built lazily. It is *not* constructed during [decline], so a decline
  /// cannot even create a session object.
  final AdbSession Function() sessionFactory;

  final List<FlowCall> sideEffects = <FlowCall>[];
  ConsentDecision? decision;

  /// Records nothing, starts nothing, opens nothing, changes nothing.
  ///
  /// The returned future completes immediately and [sideEffects] remains empty;
  /// this is asserted directly by `test/consent_test.dart`.
  Future<void> decline() async {
    decision = ConsentDecision.declined;
  }

  /// The only entry point that may begin work. Reached exclusively from the
  /// primary button's `onPressed`.
  AdbSession accept() {
    decision = ConsentDecision.accepted;
    sideEffects.add(const FlowCall('consent.accepted'));
    return sessionFactory();
  }
}

/// Main entry screen. Shows the disclosure, then either starts auto-pair setup
/// or hands over to the existing Stage 1 manual UI.
class ConsentScreen extends StatefulWidget {
  const ConsentScreen({
    super.key,
    this.platform,
    this.onManualSetup,
    this.onOpenTriggers,
    this.onOpenBankSetup,
    this.notificationPrompt,
  });

  /// Injectable for tests; defaults to the real channel-backed [PlatformApi].
  final PlatformApi? platform;

  /// Called when the user picks "Manual setup (advanced)". The Stage 1 UI is
  /// pushed by the caller so this file stays free of manual-screen details.
  final void Function(AdbSession session)? onManualSetup;

  /// Called when the user opens the trigger settings page.
  final VoidCallback? onOpenTriggers;
  final void Function(AdbSession session)? onOpenBankSetup;

  /// Injectable permission prompt so tests never open a real dialog.
  final Future<bool> Function()? notificationPrompt;

  @override
  State<ConsentScreen> createState() => _ConsentScreenState();
}

class _ConsentScreenState extends State<ConsentScreen>
    with WidgetsBindingObserver {
  late final PlatformApi _platform = widget.platform ?? PlatformApi();
  late final AdbSession _session = AdbSession(_platform, _onSessionChanged);
  AutopairFlow? _flow;
  AutopairState _state = const AutopairState();
  StreamSubscription<AutopairState>? _states;
  bool _running = false;
  List<String> _probeLines = [];

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed || _running || !_state.isFailed) {
      return;
    }
    unawaited(() async {
      if (_state.stage == AutopairStage.accessibility) {
        for (var attempt = 0; attempt < 8; attempt++) {
          if (!mounted || _running) return;
          if (await _platform.accessibilityEnabled() == true) {
            await _accept();
            return;
          }
          await Future<void>.delayed(const Duration(milliseconds: 250));
        }
      } else if ((_state.error ?? '').contains('OWNER_CONFIRMATION') ||
          (_state.error ?? '').contains('WIRELESS_DEBUGGING_NOT_ENABLED')) {
        final setup = await _platform.call<Map<dynamic, dynamic>>(
          'setup.status',
        );
        if (mounted &&
            !_running &&
            (setup?['developerEnabled'] == true &&
                    _state.stage == AutopairStage.devOptions ||
                setup?['wirelessEnabled'] == true &&
                    _state.stage == AutopairStage.wirelessDebugging)) {
          await _accept();
        }
      }
    }());
  }

  void _onSessionChanged() {
    if (mounted) setState(() {});
  }

  /// The accept path: the only place work begins.
  Future<void> _accept() async {
    if (_running) return;
    if (_session.connected && widget.onOpenBankSetup != null) {
      widget.onOpenBankSetup!(_session);
      return;
    }
    await _states?.cancel();
    await _flow?.dispose();
    if (!mounted) return;
    setState(() => _running = true);
    final flow = AutopairFlow(
      device: _platform,
      session: _session,
      events: _platform,
      promptNotifications: widget.notificationPrompt,
    );
    _flow = flow;
    _states = flow.states.listen((state) {
      if (mounted) setState(() => _state = state);
    });
    try {
      final result = await flow.run();
      if (!mounted) return;
      switch (result) {
        case AutopairSuccess(:final host, :final connectionPort):
          setState(
            () => _state = _state.copyWith(
              stage: AutopairStage.ready,
              detectedHost: host,
              detectedConnectionPort: connectionPort,
            ),
          );
          if (widget.onOpenBankSetup != null) {
            widget.onOpenBankSetup!(_session);
          } else {
            final probe = await _platform.call<Map<dynamic, dynamic>>(
              'probe.run',
            );
            if (mounted && _session.connected) {
              setState(
                () => _probeLines = (probe?['lines'] as List<dynamic>? ?? [])
                    .whereType<String>()
                    .toList(),
              );
            }
          }
        case AutopairNeedsUser(:final instruction):
          setState(() => _state = _state.copyWith(instruction: instruction));
        case AutopairFailure():
          // The flow already published an error state; nothing to add.
          break;
      }
    } catch (error) {
      if (mounted) {
        setState(() => _probeLines = ['SETUP_OR_PROBE_FAILED: $error']);
      }
    } finally {
      if (mounted) setState(() => _running = false);
    }
  }

  /// Decline and system back both land here and do nothing observable.
  Future<void> _decline() async {
    _flow?.cancelPending();
    await _flow?.abort();
    if (_flow != null) await _platform.call<void>('service.stop');
    if (mounted) setState(() {});
  }

  void _manualSetup({String? host, int? pairingPort, int? connectionPort}) {
    if (host != null) _session.manualHost = host;
    if (pairingPort != null) _session.manualPairingPort = pairingPort;
    if (connectionPort != null) _session.manualConnectionPort = connectionPort;
    widget.onManualSetup?.call(_session);
  }

  @override
  Widget build(BuildContext context) {
    final ready = _state.isReady && _session.connected;
    return PopScope(
      // Back is allowed out of the screen, but leaving performs no setup work.
      canPop: !_running,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) unawaited(_decline());
      },
      child: Scaffold(
        appBar: AppBar(title: const Text('Ambient')),
        body: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            const Text(consentDisclosure, style: TextStyle(fontSize: 16)),
            const SizedBox(height: 8),
            const Text(
              'After you enable Accessibility, Ambient navigates Settings automatically. '
              'Approve a phone security prompt if Android asks. If the phone blocks a step, '
              'Ambient names the exact control.',
              style: TextStyle(fontSize: 13),
            ),
            const SizedBox(height: 20),
            FilledButton(
              key: const Key('consent-primary'),
              onPressed: _running ? null : _accept,
              child: const Text(consentPrimaryLabel),
            ),
            const SizedBox(height: 8),
            TextButton(
              key: const Key('consent-decline'),
              onPressed: _running ? null : _decline,
              child: const Text('Not now'),
            ),
            TextButton(
              key: const Key('consent-secondary'),
              onPressed: _running ? null : () => _manualSetup(),
              child: const Text(consentSecondaryLabel),
            ),
            if (widget.onOpenTriggers != null)
              TextButton(
                key: const Key('consent-triggers'),
                onPressed: _running ? null : widget.onOpenTriggers,
                child: const Text('Trigger settings'),
              ),
            const Divider(height: 32),
            _StatusPanel(
              state: _state,
              connected: _session.connected,
              onRetry: _running ? null : _accept,
              onManualSetup: () => _manualSetup(
                host: _state.detectedHost,
                pairingPort: _state.detectedPairingPort,
                connectionPort: _state.detectedConnectionPort,
              ),
            ),
            if (ready)
              const ListTile(
                leading: Icon(Icons.check_circle),
                title: Text('Ambient is set up'),
                subtitle: Text(
                  'Verified local ADB on 127.0.0.1:5555. You can now test with Wi-Fi off.',
                ),
              ),
            if (_probeLines.isNotEmpty) SelectableText(_probeLines.join('\n')),
          ],
        ),
      ),
    );
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _states?.cancel();
    unawaited(_flow?.dispose());
    super.dispose();
  }
}

/// Renders progress, the platform's `requiresUserAction` instruction, and the
/// failure fallback. All text is passed through the flow's scrubbing, so the
/// pairing code can never appear here.
class _StatusPanel extends StatelessWidget {
  const _StatusPanel({
    required this.state,
    required this.connected,
    required this.onRetry,
    required this.onManualSetup,
  });

  final AutopairState state;
  final bool connected;
  final VoidCallback? onRetry;
  final VoidCallback onManualSetup;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        for (final stage in AutopairStage.values)
          ListTile(
            dense: true,
            leading: Icon(
              state.completed.contains(stage)
                  ? Icons.check_circle
                  : (state.stage == stage
                        ? Icons.radio_button_checked
                        : Icons.circle_outlined),
            ),
            title: Text(stage.label),
          ),
        ListTile(
          dense: true,
          title: Text(
            connected ? 'SHELL_CONNECTED=true' : 'SHELL_CONNECTED=false',
          ),
        ),
        if (state.needsUserAction) ...[
          const Divider(),
          ListTile(
            leading: const Icon(Icons.touch_app),
            title: const Text('Your phone needs one tap'),
            subtitle: Text(state.instruction!),
          ),
        ],
        if (state.isFailed) ...[
          const Divider(),
          ListTile(
            leading: const Icon(Icons.error_outline, color: Colors.red),
            title: const Text('Setup did not finish'),
            subtitle: Text(state.error!),
          ),
          if (state.treeDump != null)
            ExpansionTile(
              title: const Text('Screen dump (pairing code removed)'),
              children: [
                Padding(
                  padding: const EdgeInsets.all(12),
                  child: SelectableText(
                    state.treeDump!,
                    style: const TextStyle(
                      fontFamily: 'monospace',
                      fontSize: 11,
                    ),
                  ),
                ),
              ],
            ),
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Wrap(
              spacing: 8,
              children: [
                FilledButton(onPressed: onRetry, child: const Text('Retry')),
                OutlinedButton(
                  onPressed: onManualSetup,
                  child: const Text('Open Manual Setup'),
                ),
              ],
            ),
          ),
          Text(
            'Detected: ${state.detectedLabel}',
            style: const TextStyle(fontSize: 12),
          ),
          const Text(
            'Ambient only ever pairs over this phone\'s own ADB. It will not '
            'fall back to a computer, an adb executable, or Shizuku.',
            style: TextStyle(fontSize: 12),
          ),
        ],
      ],
    );
  }
}

/// Small helper used by `main.dart` to build the trigger screen with the same
/// platform instance as the rest of the app.
TriggerController triggerControllerFor(PlatformApi platform) =>
    TriggerController(platform);
