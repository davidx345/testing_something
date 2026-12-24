import 'package:ambient_android/device_controller.dart';
import 'package:ambient_android/task_run.dart';
import 'package:ambient_android/trigger.dart';
import 'package:ambient_android/trigger_coordinator.dart';
import 'package:flutter_test/flutter_test.dart';

/// A platform stub that records every channel call, so tests can assert that a
/// cancel really reached the device and that a blank trigger did not.
class FakePlatform implements TriggerRunner {
  final calls = <String>[];
  int runCount = 0;
  String? lastTask;

  @override
  Future<void> cancelTask() async => calls.add('agent.cancelTask');

  Future<void> runTask(String task) async {
    runCount++;
    lastTask = task;
  }
}

void main() {
  late FakePlatform platform;
  late TaskTriggerBus bus;
  late TaskRunController runs;
  late TriggerCoordinator coordinator;
  final disposers = <Future<void> Function()>[];

  /// Builds a coordinator over a fresh bus/run pair, tracking it for teardown.
  TriggerCoordinator make() {
    final c = TriggerCoordinator(
      platform: platform,
      bus: bus,
      runs: runs,
      runTask: platform.runTask,
    );
    disposers.add(c.dispose);
    return c;
  }

  setUp(() {
    platform = FakePlatform();
    bus = TaskTriggerBus();
    runs = TaskRunController();
    coordinator = make();
  });

  /// A separate coordinator/run controller, for tests that need a clean slate
  /// without disturbing the shared one.
  TriggerCoordinator isolated(TaskRunController localRuns) {
    final c = TriggerCoordinator(
      platform: platform,
      bus: TaskTriggerBus(),
      runs: localRuns,
      runTask: platform.runTask,
    );
    disposers.add(c.dispose);
    return c;
  }

  group('trigger event routing', () {
    test('a valid trigger starts exactly one run', () async {
      final c = make();
      c.handle({
        'type': 'trigger',
        'task': 'open Moniepoint',
        'source': 'QS_TILE',
      });
      await Future<void>.delayed(Duration.zero);

      expect(platform.runCount, 1);
      expect(platform.lastTask, 'open Moniepoint');
      expect(runs.current?.task.text, 'open Moniepoint');
      expect(runs.current?.source, 'QS_TILE');
    });

    test('a blank transcript never starts a run', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': '   ', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      expect(platform.runCount, 0);
      expect(runs.current, isNull);
    });

    test('a non-trigger event is ignored', () async {
      final c = make();
      c.handle({'type': 'log', 'line': 'something'});
      c.handle({'type': 'handoff', 'token': 't'});
      await Future<void>.delayed(Duration.zero);

      expect(platform.runCount, 0);
    });

    test('a malformed payload is ignored', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 42});
      c.handle('not a map');
      c.handle(null);
      await Future<void>.delayed(Duration.zero);

      expect(platform.runCount, 0);
    });

    test('a second trigger while running does not replace the task', () async {
      final c = make();
      c.handle({
        'type': 'trigger',
        'task': 'first task',
        'source': 'WAKE_WORD',
      });
      await Future<void>.delayed(Duration.zero);
      c.handle({
        'type': 'trigger',
        'task': 'second task',
        'source': 'WAKE_WORD',
      });
      await Future<void>.delayed(Duration.zero);

      expect(
        platform.runCount,
        1,
        reason: 'the in-flight task must not be replaced',
      );
      expect(runs.current?.task.text, 'first task');
    });

    test('all three sources map to the documented wire names', () async {
      for (final source in ['QS_TILE', 'NOTIFICATION_ACTION', 'WAKE_WORD']) {
        final localRuns = TaskRunController();
        final c = isolated(localRuns);
        c.handle({
          'type': 'trigger',
          'task': 'task for $source',
          'source': source,
        });
        await Future<void>.delayed(Duration.zero);
        expect(localRuns.current?.source, source);
        localRuns.finish();
      }
    });

    test('an unknown source degrades to MANUAL rather than crashing', () async {
      final c = make();
      c.handle({
        'type': 'trigger',
        'task': 'a task',
        'source': 'SOMETHING_NEW',
      });
      await Future<void>.delayed(Duration.zero);

      expect(runs.current?.source, 'MANUAL');
    });
  });

  group('task status', () {
    test('shows Heard: with the transcribed task', () async {
      final c = make();
      c.handle({
        'type': 'trigger',
        'task': 'pay my rent',
        'source': 'WAKE_WORD',
      });
      await Future<void>.delayed(Duration.zero);

      expect(runs.current?.headline, 'Heard: pay my rent');
      expect(runs.current?.state, TaskRunState.running);
    });

    test('finishes only when the platform reports it finished', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);
      expect(runs.current?.state, TaskRunState.running);

      c.observeLog('AGENT_FINISHED');
      expect(runs.current?.state, TaskRunState.finished);
    });

    test('a failure log surfaces the real reason', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      c.observeLog('AGENT_FAILED Target control not found');
      expect(runs.current?.state, TaskRunState.failed);
      expect(runs.current?.statusLine, contains('Target control not found'));
    });

    test('a budget stop is reported as finished, not failed', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      c.observeLog('AGENT_STEP_LIMIT');
      expect(runs.current?.state, TaskRunState.finished);
      expect(runs.current?.statusLine, contains('step limit'));
    });

    test('a late log cannot resurrect a cancelled run', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      c.observeLog('AGENT_CANCELLED: CANCELLED_BY_VOICE');
      expect(runs.current?.state, TaskRunState.cancelled);

      // A trailing log line must not flip a terminal state.
      c.observeLog('AGENT_FINISHED');
      expect(runs.current?.state, TaskRunState.cancelled);
    });
  });

  group('cancel and barge-in', () {
    test('a triggerCancelled event marks the run cancelled', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      c.handle({'type': 'triggerCancelled'});
      expect(runs.current?.state, TaskRunState.cancelled);
    });

    test('an explicit cancel reaches the platform', () async {
      final c = make();
      c.handle({'type': 'trigger', 'task': 'a task', 'source': 'WAKE_WORD'});
      await Future<void>.delayed(Duration.zero);

      await c.cancel();

      expect(platform.calls, contains('agent.cancelTask'));
      expect(runs.current?.state, TaskRunState.cancelled);
    });

    test('cancel does nothing when no task is running', () async {
      final c = make();
      await c.cancel();

      expect(platform.calls, isEmpty);
    });
  });

  group('task run controller', () {
    test('rejects a task when one is already running', () {
      final controller = TaskRunController();
      expect(controller.accept(const TriggeredTask('one')), isTrue);
      expect(controller.accept(const TriggeredTask('two')), isFalse);
      expect(controller.current?.task.text, 'one');
    });

    test('clear only removes a terminal run', () {
      final controller = TaskRunController();
      controller.accept(const TriggeredTask('one'));
      controller.clear();
      expect(
        controller.current,
        isNotNull,
        reason: 'a running task must not be cleared',
      );

      controller.finish();
      controller.clear();
      expect(controller.current, isNull);
    });

    test('terminal states are recorded as terminal', () {
      expect(TaskRunState.cancelled.isTerminal, isTrue);
      expect(TaskRunState.finished.isTerminal, isTrue);
      expect(TaskRunState.failed.isTerminal, isTrue);
      expect(TaskRunState.running.isTerminal, isFalse);
      expect(TaskRunState.idle.isTerminal, isFalse);
    });
  });

  group('microphone gating', () {
    test('the mic never comes up without an explicit user action', () {
      const config = TriggerConfig(
        mode: TriggerMode.wakeWord,
        listening: false,
      );
      expect(shouldListen(config, userAsked: false), isFalse);
    });

    test('a stored wake-word mode alone never starts listening', () {
      const config = TriggerConfig(mode: TriggerMode.wakeWord, listening: true);
      expect(
        shouldListen(config, userAsked: false),
        isFalse,
        reason: 'restoring from disk must not bring the mic up',
      );
    });

    test('listening requires both the mode and the user request', () {
      const config = TriggerConfig(
        mode: TriggerMode.wakeWord,
        listening: false,
      );
      expect(shouldListen(config, userAsked: true), isTrue);
    });

    test('the mic label never claims a state that is not real', () {
      expect(micIndicatorLabel(listening: false), contains('off'));
      expect(micIndicatorLabel(listening: true), contains('listening'));
    });
  });

  tearDown(() async {
    for (final dispose in disposers) {
      await dispose();
    }
    disposers.clear();
    await coordinator.dispose();
    await bus.close();
  });
}
