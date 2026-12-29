import 'dart:async';

import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/autopair_contract.dart';
import 'package:ambient_android/autopair_flow.dart';
import 'package:ambient_android/device_controller.dart';
import 'package:ambient_android/pairing_runner.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:ambient_android/shell_bridge.dart';
import 'package:flutter_adb/flutter_adb.dart';
import 'package:flutter_test/flutter_test.dart';

/// In-memory [DeviceController] + [PlatformApi] replacement.
///
/// Every call is recorded so a test can assert exactly what was (and was not)
/// touched. The autopair event stream is the real broadcaster the flow
/// subscribes to, so the test drives the flow exactly like Kotlin would.
class FakeDevice extends PlatformApi
    implements DeviceController, AutopairEvents {
  FakeDevice({this.notificationsGranted = true, this.accessibilityOn = true});

  bool notificationsGranted;
  bool accessibilityOn;
  bool grantedAfterRequest = false;

  final calls = <String>[];
  final methodCalls = <String>[];

  final _events = StreamController<Object?>.broadcast();

  @override
  Stream<AutopairEvent> get autopairStream =>
      _events.stream.map(AutopairEvent.decode);

  void emit(Object? raw) => _events.add(raw);

  Future<void> closeEvents() => _events.close();

  @override
  Future<bool> notificationPermission() async {
    calls.add('notificationPermission');
    return notificationsGranted;
  }

  @override
  Future<bool> requestNotificationPermission() async {
    calls.add('requestNotificationPermission');
    return grantedAfterRequest;
  }

  @override
  Future<bool> accessibilityEnabled() async {
    calls.add('accessibilityEnabled');
    return accessibilityOn;
  }

  @override
  Future<void> openAccessibilitySettings() async {
    calls.add('openAccessibilitySettings');
  }

  @override
  Future<TriggerConfig> triggerConfig() async {
    calls.add('triggerConfig');
    return const TriggerConfig();
  }

  @override
  Future<void> saveTriggerMode(TriggerMode mode) async {
    calls.add('saveTriggerMode');
  }

  @override
  Future<bool> wakeListening() async {
    calls.add('wakeListening');
    return false;
  }

  // The MethodChannel methods the flow reaches through AdbSession.

  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    methodCalls.add(method);
    switch (method) {
      case 'identity.read':
        return null;
      case 'identity.write':
        return null;
      default:
        return null;
    }
  }

  @override
  Future<void> autopairStart() async => calls.add('autopair.start');

  @override
  Future<void> autopairConfirmPaired() async =>
      calls.add('autopair.confirmPaired');

  @override
  Future<void> autopairAbort() async => calls.add('autopair.abort');

  @override
  Future<String?> autopairDumpTree() async => null;

  @override
  Future<void> log(String line) async {}
}

/// A [PairingTransport] that records the code and returns a scripted outcome.
class FakePairing implements PairingTransport {
  FakePairing({this.success = true, this.error});

  bool success;
  String? error;
  String? lastHost;
  int? lastPort;
  String? lastCode;
  int cancels = 0;
  int calls = 0;

  @override
  Future<PairingOutcome> pair(
    String host,
    int port,
    String code,
    AdbCrypto crypto,
  ) async {
    calls++;
    lastHost = host;
    lastPort = port;
    lastCode = code;
    return PairingOutcome(success, error);
  }

  @override
  void cancel() => cancels++;
}

/// A [ShellEntry] stand-in for the happy path. It returns a bridge whose only
/// purpose is to occupy the `bridge` field; no socket is opened.
Future<ShellBridge> verifiedEntry(AdbConnection connection) async =>
    UnsafeFakeBridge();

/// A `ShellBridge` that refuses every real shell operation. Using the real
/// [ShellBridge] type keeps the seam honest while guaranteeing no socket work
/// can happen in a test.
///
/// Lifecycle members ([close]) are deliberately safe no-ops: `AdbSession`
/// always tears its bridge down, including on the success path, and a fixture
/// that throws during teardown would mask the behaviour under test.
class UnsafeFakeBridge implements ShellBridge {
  int wireless = 1;

  @override
  Future<ShellResult> exec(String command) async {
    switch (command) {
      case 'settings get global adb_enabled':
        return const ShellResult(0, '1\n');
      case 'settings put global adb_wifi_enabled 0':
        wireless = 0;
        return const ShellResult(0, '');
      case 'settings get global adb_wifi_enabled':
        return ShellResult(0, '$wireless\n');
      case 'echo SHELL_OK':
        return const ShellResult(0, 'SHELL_OK\n');
      default:
        throw UnsupportedError('Unexpected test shell command: $command');
    }
  }

  @override
  Future<void> close() async {}

  @override
  dynamic noSuchMethod(Invocation invocation) => throw UnsupportedError(
    'The fake bridge must not be used for real shell work in tests',
  );
}

/// A [ShellEntry] that fails exactly like the production marker check does,
/// without opening a socket.
Future<ShellBridge> unverifiedEntry(AdbConnection connection) async =>
    throw StateError(
      'ADB connection did not return the shell verification marker',
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late FakeDevice device;
  late FakePairing pairing;
  late AdbSession session;

  setUp(() {
    device = FakeDevice();
    pairing = FakePairing();
    session = AdbSession(device, () {}, pairing: pairing);
    // No socket is ever opened in tests: every transport seam is replaced.
    session.establish = (connection) async => null;
    session.alive = (connection) => true;
    session.entry = verifiedEntry;
    session.modeService = (_, service) async => service == 'tcpip:5555'
        ? 'restarting in TCP mode port: 5555'
        : 'restarting in USB mode';
    session.tcpPortOpen = () async => false;
    session.fixedRetryDelay = Duration.zero;
    session.fixedAttempts = 2;
  });

  tearDown(() async {
    await device.closeEvents();
    await session.disconnect();
  });

  /// Drives a full happy-path script over the event stream.
  ///
  /// [AutopairFlow.run] subscribes synchronously before its first await, so
  /// emitting after a microtask drain is deterministic.
  Future<void> scriptHappyPath({
    String host = '192.168.1.42',
    int pairingPort = 41765,
    int connectionPort = 37891,
    String code = '123456',
  }) async {
    await pumpEventQueue();
    device.emit({'type': 'step', 'step': 'ENABLING_DEV_OPTIONS'});
    device.emit({'type': 'step', 'step': 'WIRELESS_DEBUGGING'});
    device.emit({'type': 'step', 'step': 'READING_CODE'});
    device.emit({
      'type': 'credentials',
      'host': host,
      'pairingPort': pairingPort,
      'code': code,
    });
    await pumpEventQueue();
    device.emit({
      'type': 'connectionPort',
      'host': host,
      'port': connectionPort,
    });
    device.emit({'type': 'step', 'step': 'DONE'});
  }

  group('successful auto-pair', () {
    test('pairs and connects, and only then reports ready', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await scriptHappyPath();
      final result = await resultFuture;

      expect(result, isA<AutopairSuccess>());
      final success = result as AutopairSuccess;
      expect(success.host, '127.0.0.1');
      expect(success.connectionPort, 5555);

      // The code reached PairingTransport and nowhere else.
      expect(pairing.lastCode, '123456');
      expect(pairing.lastHost, '127.0.0.1');
      expect(pairing.lastPort, 41765);

      // The native dialog is confirmed after start and before connecting.
      expect(
        device.calls.indexOf('autopair.start'),
        lessThan(device.calls.indexOf('autopair.confirmPaired')),
      );
      expect(flow.state.isReady, isTrue);
      expect(session.connected, isTrue);
    });

    test(
      'requests notifications and checks accessibility before autopair.start',
      () async {
        device.notificationsGranted = false;
        device.grantedAfterRequest = true;

        final flow = AutopairFlow(
          device: device,
          session: session,
          events: device,
          eventTimeout: const Duration(seconds: 5),
        );
        final resultFuture = flow.run();
        await scriptHappyPath();
        await resultFuture;

        expect(
          device.calls,
          containsAllInOrder([
            'notificationPermission',
            'requestNotificationPermission',
            'accessibilityEnabled',
            'autopair.start',
          ]),
        );
      },
    );

    test('never opens accessibility settings when it is already on', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await scriptHappyPath();
      await resultFuture;

      expect(device.calls, isNot(contains('openAccessibilitySettings')));
    });
  });

  group('abort and fallback when the resource ids do not match', () {
    /// The Kotlin coordinator reports a mismatch by emitting an `error` event
    /// carrying the node-tree dump. Dart must stop, surface the exact error,
    /// and offer manual setup prefilled with whatever was legitimately seen.
    test('an error event stops the flow and prefills manual setup', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await pumpEventQueue();
      device.emit({'type': 'step', 'step': 'READING_CODE'});
      device.emit({
        'type': 'error',
        'error': 'resource-id "pairing_code" not found in the pairing dialog',
        'treeDump': 'node text="******" resource-id="pairing_port"',
      });
      final result = await resultFuture;

      expect(result, isA<AutopairFailure>());
      final failure = result as AutopairFailure;
      expect(failure.message, contains('pairing_code'));
      expect(failure.treeDump, contains('pairing_port'));
      expect(flow.state.isFailed, isTrue);
      // No pairing attempt was made with a guessed code.
      expect(pairing.calls, 0);
      expect(session.connected, isFalse);
    });

    test('a mismatch dump can never leak a pairing code', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await pumpEventQueue();
      device.emit({
        'type': 'error',
        'error': 'pairing dialog not matched (code 448210 was on screen)',
      });
      final result = await resultFuture;

      expect(result, isA<AutopairFailure>());
      expect((result as AutopairFailure).message, isNot(contains('448210')));
      expect(result.message, contains(redactedCode));
    });

    test(
      'a pairing failure surfaces the error and offers manual setup',
      () async {
        pairing.success = false;
        pairing.error = 'Pairing failed: wrong password';
        final flow = AutopairFlow(
          device: device,
          session: session,
          events: device,
          eventTimeout: const Duration(seconds: 5),
        );
        final resultFuture = flow.run();
        await pumpEventQueue();
        device.emit({
          'type': 'credentials',
          'host': '192.168.1.42',
          'pairingPort': 41765,
          'code': '123456',
        });
        final result = await resultFuture;

        expect(result, isA<AutopairFailure>());
        final failure = result as AutopairFailure;
        expect(failure.message, contains('wrong password'));
        // Prefill uses the detected address/port only.
        expect(failure.manualHost, '192.168.1.42');
        expect(failure.manualPairingPort, 41765);
        expect(session.connected, isFalse);
      },
    );

    test('abort reaches the native coordinator', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await pumpEventQueue();
      await flow.abort();
      flow.cancelPending('Setup cancelled by the user.');
      final result = await resultFuture;

      expect(device.calls, contains('autopair.abort'));
      expect(flow.aborted, isTrue);
      expect(result, isA<AutopairFailure>());
      expect(session.connected, isFalse);
    });

    test(
      'a missing event never hangs; it fails with a manual-setup hint',
      () async {
        final flow = AutopairFlow(
          device: device,
          session: session,
          events: device,
          eventTimeout: const Duration(milliseconds: 50),
        );
        final result = await flow.run();
        expect(result, isA<AutopairFailure>());
        expect((result as AutopairFailure).message, contains('manual setup'));
        expect(session.connected, isFalse);
      },
    );

    test('a malformed credentials payload is rejected, not acted on', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await pumpEventQueue();
      device.emit({
        'type': 'credentials',
        'host': '192.168.1.42',
        'pairingPort': 41765,
        'code': 'not-a-code',
      });
      final result = await resultFuture;

      expect(result, isA<AutopairFailure>());
      expect(pairing.calls, 0);
      expect(session.connected, isFalse);
    });
  });

  group('requiresUserAction', () {
    test('surfaces the exact instruction and stops the flow', () async {
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await pumpEventQueue();
      device.emit({'type': 'step', 'step': 'ENABLING_DEV_OPTIONS'});
      device.emit({
        'type': 'requiresUserAction',
        'instruction': "Tap 'Build number' 7 times on the About phone screen",
      });
      final result = await resultFuture;

      expect(result, isA<AutopairNeedsUser>());
      expect(
        (result as AutopairNeedsUser).instruction,
        "Tap 'Build number' 7 times on the About phone screen",
      );
      expect(flow.state.needsUserAction, isTrue);
      // Progress is reported honestly: dev options is not marked done.
      expect(flow.state.completed.contains(AutopairStage.devOptions), isFalse);
      expect(pairing.calls, 0);
    });
  });

  group('SHELL_CONNECTED is gated on the verification marker', () {
    test('stays false when the shell verification fails', () async {
      session.entry = unverifiedEntry;
      final flow = AutopairFlow(
        device: device,
        session: session,
        events: device,
        eventTimeout: const Duration(seconds: 5),
      );
      final resultFuture = flow.run();
      await scriptHappyPath();
      final result = await resultFuture;

      expect(result, isA<AutopairFailure>());
      expect(
        (result as AutopairFailure).message,
        contains('verification marker'),
      );
      expect(session.connected, isFalse);
      expect(flow.state.isReady, isFalse);
      expect(flow.state.completed.contains(AutopairStage.ready), isFalse);
    });

    test(
      'AdbSession.connect leaves connected false without the marker',
      () async {
        session.entry = unverifiedEntry;
        await expectLater(
          session.connect('192.168.1.42', 37891),
          throwsA(isA<StateError>()),
        );
        expect(session.connected, isFalse);
        expect(session.bridge, isNull);
      },
    );

    test(
      'AdbSession.connect sets connected only after the marker passes',
      () async {
        session.entry = verifiedEntry;
        await session.connect('192.168.1.42', 37891);
        expect(session.connected, isTrue);
      },
    );

    test('the verification command and marker are the documented ones', () {
      expect(shellVerificationCommand, 'echo SHELL_OK');
      expect(shellVerificationMarker, 'SHELL_OK');
      expect(shellVerificationCommand, contains(shellVerificationMarker));
    });
  });
}
