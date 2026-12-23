import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'device_controller.dart';
import 'trigger.dart';

/// Settings page for how Ambient gets started: the Quick Settings tile /
/// notification action, or the "Ambient" wake word.
///
/// The microphone is only ever started from the button in this screen. Loading
/// the page reads the stored configuration; it never turns listening on.
class TriggerScreen extends StatefulWidget {
  const TriggerScreen({
    super.key,
    required this.controller,
    this.onRunTask,
    this.nativeTriggers,
  });

  final TriggerController controller;

  /// Sends a task string into the existing `agent.run` planner loop.
  final Future<void> Function(String task)? onRunTask;

  /// Native trigger events (`{type:'trigger', task, source}`) coming from the
  /// tile or the notification action.
  final Stream<Object?>? nativeTriggers;

  @override
  State<TriggerScreen> createState() => _TriggerScreenState();
}

class _TriggerScreenState extends State<TriggerScreen> {
  StreamSubscription<Object?>? _native;
  final _bus = TaskTriggerBus();
  String? _status;
  bool _busy = false;

  TriggerController get controller => widget.controller;

  @override
  void initState() {
    super.initState();
    // Reading the stored mode is a read-only call; it cannot start the mic.
    unawaited(_load());
    _native = widget.nativeTriggers?.listen(_onNativeTrigger);
  }

  Future<void> _load() async {
    try {
      await controller.load();
    } catch (error) {
      _status = 'Could not read trigger settings: $error';
    }
    if (mounted) setState(() {});
  }

  void _onNativeTrigger(Object? raw) {
    _bus.receiveNative(raw);
  }

  Future<void> _guard(Future<void> Function() action) async {
    setState(() => _busy = true);
    try {
      await action();
    } catch (error) {
      _status = 'ERROR: $error';
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final config = controller.config;
    final listening = shouldListen(config, userAsked: controller.listening);
    return Scaffold(
      appBar: AppBar(title: const Text('Triggers')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text(
            'Choose how you start an Ambient task. Nothing listens in the '
            'background unless you turn the wake word on here.',
          ),
          const SizedBox(height: 8),
          RadioListTile<TriggerMode>(
            value: TriggerMode.quickSettings,
            // ignore: deprecated_member_use
            groupValue: config.mode,
            // ignore: deprecated_member_use
            onChanged: _busy
                ? null
                : (mode) => _guard(() => controller.selectMode(mode!)),
            title: const Text('Quick Settings Tile / notification'),
            subtitle: const Text(
              'Add the Ambient tile to Quick Settings, or use the '
              '"Talk to Ambient" notification action. No microphone.',
            ),
          ),
          RadioListTile<TriggerMode>(
            value: TriggerMode.wakeWord,
            // ignore: deprecated_member_use
            groupValue: config.mode,
            // ignore: deprecated_member_use
            onChanged: _busy
                ? null
                : (mode) => _guard(() => controller.selectMode(mode!)),
            title: const Text('Wake word ("Ambient")'),
            subtitle: const Text(
              'Ambient listens for the wake word only while you have it '
              'started. Android shows a microphone indicator.',
            ),
          ),
          const Divider(),
          ListTile(
            leading: Icon(
              listening ? Icons.mic : Icons.mic_off,
              color: listening ? Theme.of(context).colorScheme.error : null,
            ),
            title: Text(micIndicatorLabel(listening: listening)),
            subtitle: Text(
              listening
                  ? 'Speak "Ambient" followed by your task. Press Stop to end '
                        'listening.'
                  : 'Microphone is off. Listening never starts on its own.',
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Row(
              children: [
                Expanded(
                  child: FilledButton(
                    onPressed: _busy || listening
                        ? null
                        : () => _guard(controller.startListening),
                    child: const Text('Start listening for "Ambient"'),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: OutlinedButton(
                    onPressed: _busy || !listening
                        ? null
                        : () => _guard(controller.stopListening),
                    child: const Text('Stop listening'),
                  ),
                ),
              ],
            ),
          ),
          if (!listening)
            const Text(
              'The microphone stays off until you press Start listening. '
              'Leaving this screen or closing Ambient does not start it.',
            ),
          if (_status != null) ...[
            const SizedBox(height: 12),
            Text(_status!, style: const TextStyle(color: Colors.red)),
          ],
          if (widget.nativeTriggers != null) ...[
            const Divider(),
            const Text('Last task from a tile or notification trigger:'),
            StreamBuilder<TriggeredTask>(
              stream: _bus.received,
              builder: (context, snapshot) {
                final task = snapshot.data;
                if (task == null) return const Text('Nothing received yet.');
                return ListTile(
                  title: Text(task.text),
                  subtitle: Text('Source: ${task.source ?? 'unknown'}'),
                );
              },
            ),
          ],
        ],
      ),
    );
  }

  @override
  void dispose() {
    _native?.cancel();
    unawaited(_bus.close());
    super.dispose();
  }
}

/// Convenience for the native side: turns a raw trigger event into a task and
/// feeds the planner. Returns false for blank or malformed events.
Future<bool> dispatchTrigger(
  Object? raw, {
  required TaskTriggerBus bus,
  required Future<void> Function(String task) runTask,
}) async {
  if (raw is! Map) return false;
  final message = Map<Object?, Object?>.from(raw);
  if (message['type'] != 'trigger') return false;
  final text = message['task'];
  if (text is! String) return false;
  final task = TriggeredTask(
    text,
    source: TriggerSource.fromWire(message['source']).wireName,
  );
  if (!bus.submit(task)) return false;
  await runTask(task.text.trim());
  return true;
}
