import 'dart:async';

import 'device_controller.dart';

/// Decides which trigger mode is active and records what the user explicitly
/// asked for.
///
/// Pure Dart with an injected [DeviceController]: no channel, no microphone, no
/// plugin. The critical safety property encoded here is that [startListening]
/// is the *only* way listening can turn on, and it is only ever called from a
/// user gesture.
class TriggerController {
  TriggerController(this.device);

  final DeviceController device;

  /// Every method routed to the device, in order. A consent decline asserts
  /// this list is still empty.
  final List<DeviceCall> calls = <DeviceCall>[];

  TriggerConfig config = const TriggerConfig();

  /// True while the microphone is expected to be live.
  bool get listening => config.listening;

  Future<void> load() async {
    calls.add(const DeviceCall('trigger.status'));
    config = await device.triggerConfig();
  }

  /// Persists the selected mode through `trigger.setMode`.
  ///
  /// Kotlin accepts only `"tile"` or `"wake"`. Selecting anything other than
  /// the wake word also stops listening first, so there is no path where the
  /// microphone keeps running for an inactive mode.
  /// Persists the selected mode through `trigger.setMode`.
  ///
  /// Kotlin accepts only `"tile"` or `"wake"`. Selecting anything other than the
  /// wake word ALSO stops the microphone first: clearing only the local flag
  /// would leave the native recognizer running for an inactive mode, which is a
  /// real privacy defect, not just a cosmetic one.
  Future<void> selectMode(TriggerMode mode) async {
    if (mode == config.mode) return;
    if (mode != TriggerMode.wakeWord && config.listening) {
      calls.add(const DeviceCall('wake.stop'));
      await device.stopWakeWord();
    }
    calls.add(DeviceCall('trigger.setMode', {'mode': mode.setModeArg}));
    await device.saveTriggerMode(mode);
    config = config.copyWith(
      mode: mode,
      listening: mode == TriggerMode.wakeWord ? config.listening : false,
    );
  }

  /// Explicit user action only. Never called from [load] or from any timer.
  ///
  /// Order matters: RECORD_AUDIO is requested first, so a fresh install shows
  /// the system dialog instead of failing inside `wake.start`. Kotlin's
  /// `wake.start` additionally requires the accessibility service and the
  /// notification permission, and throws with a clear message otherwise. That
  /// error is surfaced rather than swallowed, and listening is only mirrored
  /// locally once the native call actually succeeded.
  Future<void> startListening() async {
    if (config.listening) return;
    calls.add(const DeviceCall('permissions.audio'));
    final granted = await device.requestAudioPermission();
    if (!granted) {
      throw StateError(
        'Microphone permission was not granted, so Ambient cannot listen for '
        'the wake word. Grant it in Android Settings and try again.',
      );
    }
    calls.add(
      DeviceCall('trigger.setMode', {'mode': TriggerMode.wakeWord.setModeArg}),
    );
    await device.saveTriggerMode(TriggerMode.wakeWord);
    calls.add(const DeviceCall('wake.start'));
    await device.startWakeWord();
    config = config.copyWith(mode: TriggerMode.wakeWord, listening: true);
  }

  Future<void> stopListening() async {
    if (!config.listening) return;
    calls.add(const DeviceCall('wake.stop'));
    await device.stopWakeWord();
    config = config.copyWith(listening: false);
  }
}

/// How a task string entered the app.
enum TriggerSource {
  quickSettingsTile('QS_TILE'),
  notificationAction('NOTIFICATION_ACTION'),
  wakeWord('WAKE_WORD'),
  manual('MANUAL');

  const TriggerSource(this.wireName);
  final String wireName;

  static TriggerSource fromWire(Object? value) {
    if (value is String) {
      for (final source in TriggerSource.values) {
        if (source.wireName == value) return source;
      }
    }
    return TriggerSource.manual;
  }

  /// Human-readable label for the trigger log.
  String get label => switch (this) {
    TriggerSource.quickSettingsTile => 'Quick Settings tile',
    TriggerSource.notificationAction => 'Notification action',
    TriggerSource.wakeWord => 'Wake word',
    TriggerSource.manual => 'Typed in the app',
  };
}

/// The single funnel from "something was triggered" to "the planner runs".
///
/// Both the native triggers (tile, notification action) and the Dart-side wake
/// word route through here, so the task text the user spoke is recorded and
/// shown before it reaches `agent.run`.
class TaskTriggerBus {
  TaskTriggerBus();

  final _received = StreamController<TriggeredTask>.broadcast();

  /// Fires for every accepted trigger, including ones the UI ignores.
  Stream<TriggeredTask> get received => _received.stream;

  /// Rejects blank transcripts so a misheard wake word cannot start an empty
  /// plan.
  bool submit(TriggeredTask task) {
    if (!task.isRunnable) return false;
    _received.add(task);
    return true;
  }

  /// Interprets a native `{type:'trigger'}` event payload.
  bool receiveNative(Object? raw) {
    if (raw is! Map) return false;
    final message = Map<Object?, Object?>.from(raw);
    final text = message['task'];
    if (text is! String) return false;
    return submit(
      TriggeredTask(
        text,
        source: TriggerSource.fromWire(message['source']).wireName,
      ),
    );
  }

  Future<void> close() => _received.close();
}

/// Pure decision helper used by `trigger_screen.dart` and by tests: the wake
/// word may only be listening when the mode is [TriggerMode.wakeWord] *and* the
/// user asked for it. A store restored from disk can therefore never bring the
/// microphone up on its own.
bool shouldListen(TriggerConfig config, {required bool userAsked}) =>
    userAsked && config.mode == TriggerMode.wakeWord;

/// Text shown next to the microphone indicator. Never mentions a recording
/// state that is not real.
String micIndicatorLabel({required bool listening}) =>
    listening ? 'Microphone live — listening for "Ambient"' : 'Microphone off';
