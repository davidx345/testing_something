import 'device_controller.dart';

/// Where a triggered task has got to.
///
/// Pure Dart so the whole state machine is unit-testable with no channel and no
/// device. Every transition is driven by a real signal (a native event or a
/// channel call result); nothing is inferred or assumed to have succeeded.
enum TaskRunState {
  idle('Idle'),
  running('Running…'),
  cancelled('Cancelled'),
  finished('Finished'),
  failed('Failed');

  const TaskRunState(this.label);
  final String label;

  bool get isTerminal =>
      this == TaskRunState.cancelled ||
      this == TaskRunState.finished ||
      this == TaskRunState.failed;
}

/// One triggered task and its outcome, for display as "Heard: …".
class TaskRun {
  const TaskRun({
    required this.task,
    required this.source,
    this.state = TaskRunState.running,
    this.detail,
  });

  final TriggeredTask task;
  final String source;
  final TaskRunState state;
  final String? detail;

  TaskRun copyWith({TaskRunState? state, String? detail}) => TaskRun(
    task: task,
    source: source,
    state: state ?? this.state,
    detail: detail ?? this.detail,
  );

  /// Exactly what the UI shows. Kept here so tests assert the real string.
  String get headline => 'Heard: ${task.text}';
  String get statusLine =>
      detail == null ? state.label : '${state.label} — $detail';
}

/// Tracks the running task so "Heard: …" and the per-task status are real rather
/// than decorative.
///
/// Ordering rule that matters: a trigger is only accepted while [idle]. A second
/// transcript arriving mid-run (which the re-arming native listener can easily
/// produce) must not silently replace the task in flight.
class TaskRunController {
  final List<DeviceCall> calls = <DeviceCall>[];

  TaskRun? _current;
  TaskRun? get current => _current;

  bool get isRunning => _current?.state == TaskRunState.running;

  /// Records an inbound trigger. Returns false when it was rejected.
  bool accept(TriggeredTask task) {
    if (!task.isRunnable) return false;
    if (isRunning) return false;
    _current = TaskRun(task: task, source: task.source ?? 'MANUAL');
    return true;
  }

  /// The task completed normally. Ignored for a task that already terminated,
  /// so a late log line cannot resurrect a cancelled run.
  void finish({String? detail}) => _settle(TaskRunState.finished, detail);

  void fail(String reason) => _settle(TaskRunState.failed, reason);

  /// A cancel was requested or confirmed by the platform.
  void cancel({String? detail}) => _settle(TaskRunState.cancelled, detail);

  void _settle(TaskRunState state, String? detail) {
    final run = _current;
    if (run == null || run.state.isTerminal) return;
    _current = run.copyWith(state: state, detail: detail);
  }

  /// Clears a finished run so the next trigger starts clean.
  void clear() {
    if (_current?.state.isTerminal ?? true) _current = null;
  }

  /// Asks the platform to stop the task. Recorded for tests to assert.
  Future<void> requestCancel(TriggerRunner runner) async {
    calls.add(const DeviceCall('agent.cancelTask'));
    await runner.cancelTask();
  }
}

/// The channel operations the run controller needs, injectable for tests.
abstract class TriggerRunner {
  Future<void> cancelTask();
}
