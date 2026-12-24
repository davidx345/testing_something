import 'package:ambient_android/device_controller.dart';
import 'package:ambient_android/trigger.dart';
import 'package:flutter_test/flutter_test.dart';

/// Records the exact order of channel calls, because the order is the contract:
/// RECORD_AUDIO must be requested *before* `wake.start` or a fresh install fails
/// inside Kotlin instead of showing the system dialog.
class RecordingDevice implements DeviceController {
  RecordingDevice({this.micGranted = true, this.wakeStartThrows});

  bool micGranted;
  Object? wakeStartThrows;
  final calls = <DeviceCall>[];

  @override
  Future<bool> requestAudioPermission() async {
    calls.add(const DeviceCall('permissions.audio'));
    return micGranted;
  }

  @override
  Future<void> startWakeWord() async {
    calls.add(const DeviceCall('wake.start'));
    final failure = wakeStartThrows;
    if (failure != null) throw failure;
  }

  @override
  Future<void> stopWakeWord() async => calls.add(const DeviceCall('wake.stop'));

  @override
  Future<void> saveTriggerMode(TriggerMode mode) async =>
      calls.add(DeviceCall('trigger.setMode', {'mode': mode.setModeArg}));

  @override
  Future<TriggerConfig> triggerConfig() async =>
      const TriggerConfig(mode: TriggerMode.quickSettings, listening: false);

  @override
  Future<bool> wakeListening() async => false;

  @override
  Future<void> cancelTask() async =>
      calls.add(const DeviceCall('agent.cancelTask'));

  // Unused by these tests.
  @override
  Future<bool> notificationPermission() async => true;
  @override
  Future<bool> requestNotificationPermission() async => true;
  @override
  Future<bool?> accessibilityEnabled() async => null;
  @override
  Future<void> openAccessibilitySettings() async {}
  @override
  Future<TriggerCapabilities> triggerCapabilities() async =>
      const TriggerCapabilities();
}

void main() {
  test('mic permission is requested before wake.start', () async {
    final device = RecordingDevice();
    final controller = TriggerController(device);

    await controller.startListening();

    final order = device.calls.map((call) => call.method).toList();
    expect(
      order.indexOf('permissions.audio'),
      lessThan(order.indexOf('wake.start')),
      reason: 'a fresh install must prompt before Kotlin is asked to listen',
    );
  });

  test('a denied mic permission never starts listening', () async {
    final device = RecordingDevice(micGranted: false);
    final controller = TriggerController(device);

    await expectLater(controller.startListening(), throwsA(isA<StateError>()));

    expect(
      device.calls.map((call) => call.method),
      isNot(contains('wake.start')),
      reason: 'listening must not be attempted without the permission',
    );
    expect(controller.listening, isFalse);
  });

  test(
    'listening is only mirrored locally after wake.start succeeds',
    () async {
      final device = RecordingDevice(
        wakeStartThrows: StateError('Enable AmbientAccessibilityService first'),
      );
      final controller = TriggerController(device);

      await expectLater(
        controller.startListening(),
        throwsA(isA<StateError>()),
      );

      expect(
        controller.listening,
        isFalse,
        reason: 'a failed native start must not be reported as listening',
      );
    },
  );

  test('a successful start records listening and the wake mode', () async {
    final device = RecordingDevice();
    final controller = TriggerController(device);

    await controller.startListening();

    expect(controller.listening, isTrue);
    expect(controller.config.mode, TriggerMode.wakeWord);
    expect(
      device.calls.map((call) => call.method),
      containsAll(<String>[
        'permissions.audio',
        'trigger.setMode',
        'wake.start',
      ]),
    );
  });

  test('startListening is a no-op when already listening', () async {
    final device = RecordingDevice();
    final controller = TriggerController(device);
    await controller.startListening();
    final afterFirst = device.calls.length;

    await controller.startListening();

    expect(device.calls.length, afterFirst);
  });

  test('stopListening is a no-op when not listening', () async {
    final device = RecordingDevice();
    final controller = TriggerController(device);

    await controller.stopListening();

    expect(device.calls, isEmpty);
  });

  test('switching away from the wake word stops listening', () async {
    final device = RecordingDevice();
    final controller = TriggerController(device);
    await controller.startListening();
    expect(controller.listening, isTrue);

    await controller.selectMode(TriggerMode.quickSettings);

    expect(
      controller.listening,
      isFalse,
      reason: 'the mic must not keep running for an inactive mode',
    );
    expect(device.calls.map((call) => call.method), contains('wake.stop'));
  });
}
