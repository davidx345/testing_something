import 'dart:async';

import 'package:flutter/services.dart';

import 'autopair_contract.dart';
import 'device_controller.dart';
import 'task_run.dart';

class PlatformApi implements DeviceController, AutopairEvents, TriggerRunner {
  static const methods = MethodChannel('ambient/platform');
  static const shell = MethodChannel('ambient/shell');
  static const events = EventChannel('ambient/events');

  /// New in Stage 2. Emits the typed auto-pair progress/credentials stream.
  static const autopair = EventChannel('ambient/autopair');

  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) =>
      methods.invokeMethod<T>(method, arguments);

  Future<void> log(String line) async => call<void>('log', {'line': line});

  /// Requests POST_NOTIFICATIONS and returns the resulting grant state.
  ///
  /// Kotlin implements exactly one method here: `permissions`, which is both
  /// the query and the request. There is no `permissions.request`.
  Future<bool> notifications() async => await call<bool>('permissions') == true;

  // --- DeviceController -----------------------------------------------------

  @override
  Future<bool> notificationPermission() => notifications();

  @override
  Future<bool> requestNotificationPermission() => notifications();

  /// Kotlin exposes **no** accessibility-state query.
  ///
  /// Reporting `true`/`false` from a guessed proxy would be dishonest, so this
  /// returns `null`, meaning "unknown". [AutopairFlow] treats unknown as
  /// "attempt `autopair.start`", which Kotlin guards with
  /// `check(AmbientAccessibilityService.connected != null)`. A failure there is
  /// surfaced verbatim and routed to [openAccessibilitySettings].
  @override
  Future<bool?> accessibilityEnabled() async => null;

  @override
  Future<void> openAccessibilitySettings() =>
      call<void>('accessibility.open').then((_) {});

  /// Reads the trigger state from `trigger.status`.
  ///
  /// Kotlin's shape is `{mode, serviceRunning, wakeWordConfigured,
  /// speechAvailable, micPermission}`. Note there is no `listening` key:
  /// `wakeWordConfigured` is the real "the user started the wake word" flag.
  @override
  Future<TriggerConfig> triggerConfig() async {
    final value = await call<Map<dynamic, dynamic>>('trigger.status');
    return TriggerConfig(
      mode: TriggerMode.fromWire(value?['mode']),
      listening: value?['wakeWordConfigured'] == true,
      speechAvailable: value?['speechAvailable'] == true,
      micPermission: value?['micPermission'] == true,
      serviceRunning: value?['serviceRunning'] == true,
    );
  }

  /// Persists the trigger mode via `trigger.setMode`.
  ///
  /// Kotlin requires exactly `"tile"` or `"wake"` and rejects anything else.
  /// `trigger.configure` is a no-argument capability query, so it is *not* used
  /// to persist anything.
  @override
  Future<void> saveTriggerMode(TriggerMode mode) =>
      call<void>('trigger.setMode', {'mode': mode.setModeArg}).then((_) {});

  /// Capability query: `trigger.configure` takes no arguments.
  @override
  Future<TriggerCapabilities> triggerCapabilities() async {
    final value = await call<Map<dynamic, dynamic>>('trigger.configure');
    return TriggerCapabilities(
      speechAvailable: value?['speechAvailable'] == true,
      wakeWord: value?['wakeWord'] as String? ?? 'Ambient',
    );
  }

  /// The real wake-word listening flag, read from `trigger.status`.
  @override
  Future<bool> wakeListening() async => (await triggerConfig()).listening;

  /// Starts wake-word listening.
  ///
  /// Kotlin guards this with the accessibility service, POST_NOTIFICATIONS and
  /// RECORD_AUDIO, and throws a descriptive error otherwise. The error is
  /// deliberately allowed to propagate so the UI can show the real reason
  /// instead of pretending the microphone came up.
  @override
  Future<void> startWakeWord() => call<void>('wake.start').then((_) {});

  @override
  Future<void> stopWakeWord() => call<void>('wake.stop').then((_) {});

  /// Runtime RECORD_AUDIO request.
  ///
  /// Without this the wake-word toggle would fail on a fresh install instead of
  /// showing the system dialog. Called before `wake.start`.
  @override
  Future<bool> requestAudioPermission() async =>
      await call<bool>('permissions.audio') == true;

  /// Stops the task currently running, without ending the session.
  @override
  Future<void> cancelTask() => call<void>('agent.cancelTask').then((_) {});

  // --- Auto-pair ------------------------------------------------------------

  /// Starts the native auto-pair coordinator. The Dart side never before this
  /// point has a code, an address, or a port.
  Future<void> autopairStart() => call<void>('autopair.start').then((_) {});

  /// Tells the native side that pairing succeeded so it can dismiss the dialog.
  Future<void> autopairConfirmPaired() =>
      call<void>('autopair.confirmPaired').then((_) {});

  /// Asks the native side to re-read the `IP address & Port` value.
  Future<void> autopairReadConnectionPort() =>
      call<void>('autopair.readConnectionPort').then((_) {});

  /// Cancels auto-pair. Called on decline/back-out and on every failure.
  Future<void> autopairAbort() => call<void>('autopair.abort').then((_) {});

  /// Returns the (already code-redacted) accessibility node-tree dump.
  Future<String?> autopairDumpTree() async {
    final dump = await call<String>('autopair.dumpTree');
    return dump == null || dump.isEmpty ? null : dump;
  }

  /// The typed auto-pair event stream. Decoding is defensive: a malformed
  /// payload becomes an error the caller can surface instead of a silent hang.
  @override
  Stream<AutopairEvent> get autopairStream =>
      autopair.receiveBroadcastStream().map(AutopairEvent.decode);
}
