import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'consent_screen.dart';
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
    _events = PlatformApi.events.receiveBroadcastStream().listen((dynamic raw) {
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

  void _openTriggers() {
    Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => TriggerScreen(
          controller: triggerControllerFor(_platform),
          onRunTask: (task) async {
            await _platform.call<void>('agent.run', {'task': task});
          },
          nativeTriggers: PlatformApi.events.receiveBroadcastStream(),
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
            onManualSetup: _openManual,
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
