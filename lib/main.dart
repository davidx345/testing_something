import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'bank_setup_screen.dart';
import 'consent_screen.dart';
import 'manual_pairing_screen.dart';
import 'manual_screen.dart';
import 'platform_api.dart';
import 'task_run.dart';
import 'trigger.dart';
import 'trigger_coordinator.dart';
import 'trigger_screen.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const AmbientApp());
}

class AmbientApp extends StatelessWidget {
  const AmbientApp({super.key});

  /// Injectable so widget tests can drive the app without real channels.
  final PlatformApi? platformOverride = null;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'Ambient Android',
    theme: ThemeData(
      colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xff00695c)),
      useMaterial3: true,
    ),
    home: AmbientRoot(platform: platformOverride),
  );
}

/// Routes ConsentScreen -> Manual setup (advanced) -> the Stage 1 UI.
///
/// ConsentScreen is the entry point. The Stage 1 four-tab UI is preserved
/// verbatim in [ManualScreen] and reached through the secondary link.
class AmbientRoot extends StatefulWidget {
  const AmbientRoot({super.key, this.platform});

  final PlatformApi? platform;

  @override
  State<AmbientRoot> createState() => _AmbientRootState();
}

class _AmbientRootState extends State<AmbientRoot> {
  late final PlatformApi _platform = widget.platform ?? PlatformApi();
  final _bus = TaskTriggerBus();
  final _runs = TaskRunController();
  late final TriggerCoordinator _coordinator;
  StreamSubscription<Object?>? _events;

  @override
  void initState() {
    super.initState();
    _coordinator = TriggerCoordinator(
      platform: _platform,
      bus: _bus,
      runs: _runs,
      runTask: (task) async {
        await _platform.call<void>('agent.run', {'task': task});
      },
    );
    // One subscription for the whole app: trigger events, handoff events and the
    // platform log lines that tell us how a task actually ended.
    _events = PlatformApi.eventStream.listen((dynamic raw) {
      if (raw is! Map) return;
      final event = Map<Object?, Object?>.from(raw);
      if (event['type'] == 'log' && event['line'] is String) {
        _coordinator.observeLog(event['line'] as String);
      } else {
        _coordinator.handle(raw);
      }
      if (mounted) setState(() {});
    }, onError: (Object error) => _coordinator.handle(null));
  }

  void _openManual(AdbSession session) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ManualScreen(platform: _platform, session: session),
      ),
    );
  }

  void _openBankSetup(AdbSession session) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => BankSetupScreen(
          platform: _platform,
          session: session,
          onManualSetup: _openManualPairing,
        ),
      ),
    );
  }

  /// The short fallback: three numbers, one action at a time.
  void _openManualPairing(AdbSession session) {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => ManualPairingScreen(
          session: session,
          initialHost: session.manualHost,
          onOpenWirelessDebugging: () =>
              _platform.call<void>('developer.open').then((_) {}),
          // The full Stage 1 screen stays reachable for Probe / Agent / AI
          // Settings, but it is no longer the first thing a stuck user meets.
          onOpenAdvanced: () => _openManual(session),
        ),
      ),
    );
  }

  void _openTriggers() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => TriggerScreen(
          controller: triggerControllerFor(_platform),
          onRunTask: (task) async {
            await _platform.call<void>('agent.run', {'task': task});
          },
          nativeTriggers: PlatformApi.eventStream,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final run = _runs.current;
    return Column(
      children: [
        // Shows what a tile/notification/wake-word trigger actually heard.
        if (run != null)
          Material(
            color: Theme.of(context).colorScheme.surfaceContainerHighest,
            child: ListTile(
              dense: true,
              title: Text(run.headline),
              subtitle: Text('${run.statusLine} • ${run.source}'),
              trailing: run.state == TaskRunState.running
                  ? TextButton(
                      onPressed: () async {
                        await _coordinator.cancel();
                        if (mounted) setState(() {});
                      },
                      child: const Text('Cancel'),
                    )
                  : IconButton(
                      icon: const Icon(Icons.close),
                      onPressed: () => setState(_runs.clear),
                    ),
            ),
          ),
        Expanded(
          child: ConsentScreen(
            platform: _platform,
            onOpenBankSetup: _openBankSetup,
            // The fallback is the SHORT flow (3 numbers), not the full Stage 1
            // screen: that screen is what caused the field failure.
            onManualSetup: _openManualPairing,
            onOpenTriggers: _openTriggers,
          ),
        ),
      ],
    );
  }

  @override
  void dispose() {
    _events?.cancel();
    _coordinator.dispose();
    _bus.close();
    super.dispose();
  }
}
