import 'dart:async';

import 'autopair_contract.dart';

/// The environment facts the consent flow depends on.
///
/// Implemented by [PlatformApi] in production and by an in-memory fake in
/// tests, so no real `MethodChannel` is ever needed to prove that a decline
/// touches nothing.
abstract class DeviceController {
  /// Whether the user has granted POST_NOTIFICATIONS.
  Future<bool> notificationPermission();

  /// Asks for POST_NOTIFICATIONS. Returns the resulting grant state.
  Future<bool> requestNotificationPermission();

  /// Whether the AccessibilityService is currently enabled in Settings.
  ///
  /// `null` means **unknown**: Kotlin exposes no accessibility-state query, and
  /// inventing an answer would risk reporting setup as done when it is not.
  /// Callers must treat `null` as "try it and let the platform refuse".
  Future<bool?> accessibilityEnabled();

  /// Opens the system Accessibility settings page. Does not change any value.
  Future<void> openAccessibilitySettings();

  /// The current trigger configuration, from `trigger.status`.
  Future<TriggerConfig> triggerConfig();

  /// Persists the trigger mode, via `trigger.setMode`.
  Future<void> saveTriggerMode(TriggerMode mode);

  /// Capability query, via `trigger.configure` (no arguments).
  Future<TriggerCapabilities> triggerCapabilities();

  /// Native wake-word listening state.
  Future<bool> wakeListening();

  /// Requests RECORD_AUDIO at runtime. Returns the resulting grant state.
  /// Must be called before [startWakeWord], otherwise a fresh install fails
  /// with a permission error instead of prompting the user.
  Future<bool> requestAudioPermission();

  /// Stops the currently running task without ending the session.
  Future<void> cancelTask();

  /// Starts wake-word listening. Kotlin requires the accessibility service, the
  /// notification permission and RECORD_AUDIO, and throws otherwise.
  Future<void> startWakeWord();

  /// Stops wake-word listening.
  Future<void> stopWakeWord();
}

/// Result of the no-argument `trigger.configure` capability query.
class TriggerCapabilities {
  const TriggerCapabilities({
    this.speechAvailable = false,
    this.wakeWord = 'Ambient',
  });

  final bool speechAvailable;
  final String wakeWord;
}

/// Selected trigger mode.
///
/// Wire values are exactly what Kotlin's `trigger.setMode` accepts: `"tile"`
/// or `"wake"`. Anything else is rejected by `require(mode in setOf(...))`.
enum TriggerMode {
  quickSettings('tile', 'Quick Settings Tile / notification'),
  wakeWord('wake', 'Wake word ("Ambient")');

  const TriggerMode(this.setModeArg, this.label);

  /// The exact `mode` argument accepted by `trigger.setMode`.
  final String setModeArg;

  final String label;

  /// Parses the `mode` value returned by `trigger.status`.
  static TriggerMode fromWire(Object? value) =>
      value == 'wake' ? TriggerMode.wakeWord : TriggerMode.quickSettings;
}

/// Immutable trigger configuration held by the native side.
class TriggerConfig {
  const TriggerConfig({
    this.mode = TriggerMode.quickSettings,
    this.listening = false,
    this.speechAvailable = false,
    this.micPermission = false,
    this.serviceRunning = false,
  });

  final TriggerMode mode;

  /// True when the native side reports `wakeWordConfigured`, i.e. the user
  /// explicitly started the wake word and it has not been stopped.
  final bool listening;

  final bool speechAvailable;
  final bool micPermission;
  final bool serviceRunning;

  TriggerConfig copyWith({
    TriggerMode? mode,
    bool? listening,
    bool? speechAvailable,
    bool? micPermission,
    bool? serviceRunning,
  }) => TriggerConfig(
    mode: mode ?? this.mode,
    listening: listening ?? this.listening,
    speechAvailable: speechAvailable ?? this.speechAvailable,
    micPermission: micPermission ?? this.micPermission,
    serviceRunning: serviceRunning ?? this.serviceRunning,
  );

  @override
  bool operator ==(Object other) =>
      other is TriggerConfig &&
      other.mode == mode &&
      other.listening == listening &&
      other.speechAvailable == speechAvailable &&
      other.micPermission == micPermission &&
      other.serviceRunning == serviceRunning;

  @override
  int get hashCode => Object.hash(
    mode,
    listening,
    speechAvailable,
    micPermission,
    serviceRunning,
  );
}

/// A task string produced by a trigger (Quick Settings tile, notification
/// action, or SpeechRecognizer transcript) that must enter the existing
/// `agent.run` planner loop.
class TriggeredTask {
  const TriggeredTask(this.text, {this.source});

  final String text;
  final String? source;

  /// Rejects empty/blank transcripts instead of starting an empty plan.
  bool get isRunnable => text.trim().isNotEmpty;
}

/// One recorded call to the device. Used by fakes to assert that a declined
/// consent path performed no side effect at all.
class DeviceCall {
  const DeviceCall(this.method, [this.arguments]);

  final String method;
  final Map<String, Object?>? arguments;

  @override
  String toString() => 'DeviceCall($method, $arguments)';
}

/// Wraps the standing `ambient/autopair` EventChannel as a broadcast stream.
abstract class AutopairEvents {
  Stream<AutopairEvent> get autopairStream;
}

/// A fake-friendly [AutopairEvents] backed by a controller the test owns.
class ManualAutopairEvents implements AutopairEvents {
  final _controller = StreamController<Object?>.broadcast();

  @override
  Stream<AutopairEvent> get autopairStream =>
      _controller.stream.map(AutopairEvent.decode);

  /// Pushes a raw payload exactly as the platform would.
  void emit(Object? raw) => _controller.add(raw);

  Future<void> close() => _controller.close();
}
