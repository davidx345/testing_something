import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'consent_screen.dart';
import 'manual_screen.dart';
import 'platform_api.dart';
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
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => ConsentScreen(
    platform: _platform,
    onManualSetup: _openManual,
    onOpenTriggers: _openTriggers,
  );
}
