import 'dart:async';

import 'device_controller.dart';
import 'platform_api.dart';
import 'task_run.dart';
import 'trigger.dart';

/// Routes native trigger events into the planner loop and keeps the UI's task
/// state in sync.
///
/// This is the missing link in Stage 3: the tile, the notification action and
/// the wake word all emit `{type:'trigger', task, source}` on `ambient/events`,
/// and until now nothing consumed it.
///
/// Everything here is driven by real signals. A task is marked finished only
/// when the platform says so; nothing is optimistically reported as success.
class TriggerCoordinator {
  TriggerCoordinator({
    required this.platform,
    required this.bus,
    required this.runs,
    required this.runTask,
  });

  /// Only the cancel operation is needed, so the coordinator depends on the
  /// narrow interface rather than the whole platform API. That keeps it
  /// testable with a fake and independent of the channel.
  final TriggerRunner platform;
  final TaskTriggerBus bus;
  final TaskRunController runs;

  /// Sends the accepted task into `agent.run`.
  final Future<void> Function(String task) runTask;

  final List<String> log = <String>[];
  StreamSubscription<Object?>? _events;

  void _record(String line) {
    log.add(line);
    if (log.length > 200) log.removeAt(0);
  }

  /// Subscribes to the standing `ambient/events` channel.
  StreamSubscription<Object?> listen() {
    _events = PlatformApi.eventStream.listen(
      handle,
      onError: (Object error) => _record('PLATFORM_ERROR: $error'),
    );
    return _events!;
  }

  /// Handles one raw event. Exposed so tests can drive it without a channel.
  void handle(Object? raw) {
    if (raw is! Map) return;
    final event = Map<Object?, Object?>.from(raw);
    switch (event['type']) {
      case 'trigger':
        unawaited(_onTrigger(event));
      case 'triggerCancelled':
        runs.cancel(detail: 'Stopped by voice command');
        _record('TRIGGER_CANCELLED');
      default:
        break;
    }
  }

  Future<void> _onTrigger(Map<Object?, Object?> event) async {
    final text = event['task'];
    if (text is! String) return;
    final task = TriggeredTask(
      text,
      source: TriggerSource.fromWire(event['source']).wireName,
    );
    // A blank transcript must never start a run, and a second trigger while a
    // task is in flight must not silently replace it.
    if (!bus.submit(task)) {
      _record('TRIGGER_REJECTED');
      return;
    }
    if (!runs.accept(task)) {
      _record('TRIGGER_BUSY_IGNORED');
      return;
    }
    _record('TRIGGER_ACCEPTED source=${task.source}');
    try {
      await runTask(task.text.trim());
    } catch (error) {
      runs.fail('$error');
      _record('TRIGGER_FAILED: $error');
      return;
    }
    // The planner loop is fire-and-forget from here: the native side reports the
    // real outcome through logs, so the run stays "running" until one arrives.
  }

  /// Explicit user cancel from the UI or a voice barge-in.
  Future<void> cancel() async {
    if (!runs.isRunning) return;
    try {
      await runs.requestCancel(platform);
      runs.cancel(detail: 'Cancelled by you');
      _record('CANCEL_REQUESTED');
    } catch (error) {
      _record('CANCEL_FAILED: $error');
    }
  }

  /// Platform log lines are the only source of truth for a task ending.
  void observeLog(String line) {
    if (line == 'SERVICE_STOPPED') {
      runs.cancel(detail: 'Session stopped');
    } else if (line.startsWith('AGENT_FINISHED')) {
      runs.finish(detail: 'Completed');
    } else if (line.startsWith('AGENT_CANCELLED')) {
      runs.cancel(detail: line.substring('AGENT_CANCELLED'.length).trim());
    } else if (line.startsWith('AGENT_FAILED')) {
      runs.fail(line.replaceFirst('AGENT_FAILED', '').trim());
    } else if (line.startsWith('AGENT_STEP_LIMIT')) {
      runs.finish(detail: 'Stopped at the step limit');
    } else if (line.startsWith('AGENT_TIME_LIMIT')) {
      runs.finish(detail: 'Stopped at the time limit');
    } else if (line.startsWith('HANDOFF_REQUIRED')) {
      _record('HANDOFF_REQUIRED');
    }
  }

  Future<void> dispose() async {
    await _events?.cancel();
    _events = null;
  }
}
