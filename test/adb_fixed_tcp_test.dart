import 'dart:async';
import 'dart:convert';
import 'dart:isolate';

import 'package:ambient_android/adb_service.dart';
import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/autopair_flow.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:ambient_android/shell_bridge.dart';
import 'package:flutter_adb/flutter_adb.dart';
import 'package:flutter_test/flutter_test.dart';

import 'autopair_flow_test.dart' show FakeDevice, FakePairing;

class FixedPlatform extends FakeDevice {
  FixedPlatform(this.storedIdentity);
  String? storedIdentity;
  bool wifi = true;
  final states = <Map<String, Object?>>[];
  final logs = <String>[];

  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    methodCalls.add(method);
    if (method == 'identity.read') return storedIdentity as T?;
    if (method == 'identity.write') {
      storedIdentity = arguments!['value'] as String;
    }
    if (method == 'network.wifiAssociated') return wifi as T;
    if (method == 'shell.state') states.add({...arguments!});
    return null;
  }

  @override
  Future<void> log(String line) async => logs.add(line);
}

class FixedShell implements ShellBridge {
  int usb = 1;
  int wifi = 1;
  bool denyUsb = false;
  bool ignoreWifi = false;
  String echo = 'SHELL_OK\n';
  Completer<void>? usbReadGate;
  final commands = <String>[];

  @override
  Future<ShellResult> exec(String command) async {
    commands.add(command);
    switch (command) {
      case 'settings get global adb_enabled':
        await usbReadGate?.future;
        return ShellResult(0, '$usb\n');
      case 'settings put global adb_enabled 1':
        if (denyUsb) return const ShellResult(1, 'Permission denied');
        usb = 1;
        return const ShellResult(0, '');
      case 'settings put global adb_wifi_enabled 0':
        if (!ignoreWifi) wifi = 0;
        return const ShellResult(0, '');
      case 'settings get global adb_wifi_enabled':
        return ShellResult(0, '$wifi\n');
      case 'echo SHELL_OK':
        return ShellResult(0, echo);
      default:
        throw UnsupportedError('Unexpected shell command: $command');
    }
  }

  @override
  Future<void> close() async {}

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Unexpected bridge operation');
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late String identity;
  late FixedPlatform platform;
  late FixedShell shell;
  late AdbSession session;
  late List<String> services;
  late List<int> connectedPorts;

  setUpAll(() async {
    final key = await Isolate.run(
      () =>
          AdbCrypto(adbKeyName: 'ambient-test@android')
              .exportKeyPairForStorage(),
    );
    identity = jsonEncode({
      'adbKeyName': 'ambient-test@android',
      'keyPair': key,
    });
  });
  setUp(() {
    platform = FixedPlatform(identity);
    shell = FixedShell();
    services = [];
    connectedPorts = [];
    session = AdbSession(platform, () {}, pairing: FakePairing());
    session.establish = (connection) async {
      connectedPorts.add(connection.port);
      return null;
    };
    session.alive = (_) => true;
    session.entry = (_) async => shell;
    session.fixedAttempts = 2;
    session.fixedRetryDelay = Duration.zero;
    session.tcpPortOpen = () async => false;
    session.modeService = (_, service) async {
      services.add(service);
      return service == 'tcpip:5555'
          ? 'restarting in TCP mode port: 5555'
          : 'restarting in USB mode';
    };
  });
  tearDown(() async {
    await session.disconnect();
    await platform.closeEvents();
    PlatformApi.shell.setMethodCallHandler(null);
  });

  test(
    'authenticated service precedes fixed echo and the only native-ready state',
    () async {
      await session.connect('127.0.0.1', 37891, publish: false);
      expect(session.connected, false);
      expect(
        platform.states.where((state) => state['connected'] == true),
        isEmpty,
      );
      await session.enableFixedTcp();
      expect(services, ['tcpip:5555']);
      expect(connectedPorts, [37891, 5555]);
      expect(shell.wifi, 0);
      expect(shell.commands.last, shellVerificationCommand);
      expect(session.fixedTcp, true);
      expect(
        platform.states.where((state) => state['connected'] == true).single,
        {'connected': true, 'port': 5555, 'fixedTcp': true},
      );
      expect(
        platform.logs,
        containsAllInOrder([
          'ADB_USB_DEBUGGING_ON=true',
          'ADB_TCPIP_REQUESTED=5555',
          'ADB_WIRELESS_DEBUGGING_OFF_VERIFIED=true',
          'SHELL_CONNECTED=true',
          'ADB_TCP_FIXED_VERIFIED=127.0.0.1:5555',
        ]),
      );
    },
  );

  test(
    'restart EOF is accepted only after verified fixed-port reconnect',
    () async {
      session.modeService = (_, service) async {
        services.add(service);
        if (service == 'tcpip:5555') {
          throw StateError('transport EOF during restart');
        }
        return '';
      };
      await session.connectForMobile('127.0.0.1', 37891);
      expect(session.fixedTcp, true);
      expect(platform.logs.any((line) => line.contains('transport EOF')), true);
    },
  );

  test('failed fixed listener never publishes shell success and includes its error', () async {
    session.establish = (connection) async =>
        connection.port == 5555 ? 'Connection refused 127.0.0.1:5555' : null;
    await expectLater(
      session.connectForMobile('127.0.0.1', 37891),
      throwsA(
        isA<StateError>().having(
          (e) => e.message,
          'diagnostic',
          contains('Connection refused'),
        ),
      ),
    );
    expect(session.connected, false);
    expect(platform.states.any((state) => state['connected'] == true), false);
    expect(platform.logs, isNot(contains('SHELL_CONNECTED=true')));
  });

  test(
    'wrong echo prevents readiness even with a successful mode acknowledgment',
    () async {
      shell.echo = 'SHELL_OKAY\n';
      await expectLater(
        session.connectForMobile('127.0.0.1', 37891),
        throwsA(
          isA<StateError>().having(
            (e) => e.message,
            'diagnostic',
            contains('ADB_TCP_FIXED_ECHO_FAILED'),
          ),
        ),
      );
      expect(session.connected, false);
    },
  );

  test('ignored Wireless debugging change prevents readiness', () async {
    shell.ignoreWifi = true;
    await expectLater(
      session.connectForMobile('127.0.0.1', 37891),
      throwsA(
        isA<StateError>().having(
          (e) => e.message,
          'diagnostic',
          contains('ADB_WIRELESS_DEBUGGING_OFF_NOT_VERIFIED'),
        ),
      ),
    );
    expect(session.connected, false);
  });

  test(
    'USB debugging is enabled and read back before switching mode',
    () async {
      shell.usb = 0;
      await session.connectForMobile('127.0.0.1', 37891);
      expect(shell.commands.take(3), [
        'settings get global adb_enabled',
        'settings put global adb_enabled 1',
        'settings get global adb_enabled',
      ]);
      expect(session.fixedTcp, true);
    },
  );

  test('USB debugging denial cannot start tcpip or report success', () async {
    shell.usb = 0;
    shell.denyUsb = true;
    await expectLater(
      session.connectForMobile('127.0.0.1', 37891),
      throwsA(
        isA<StateError>().having(
          (e) => e.message,
          'diagnostic',
          contains('ADB_USB_ENABLE_FAILED'),
        ),
      ),
    );
    expect(services, isEmpty);
    expect(session.connected, false);
  });

  test('Stop during settings read cannot send a late mode request', () async {
    await session.connect('127.0.0.1', 37891, publish: false);
    final gate = Completer<void>();
    shell.usbReadGate = gate;
    final switching = session.enableFixedTcp();
    final failed = expectLater(switching, throwsStateError);
    await pumpEventQueue();
    await session.disconnect();
    gate.complete();
    await failed;
    expect(services, isEmpty);
    expect(session.connected, false);
  });

  test(
    'Stop during restart closes a late listener and never reconnects ready',
    () async {
      final requested = Completer<void>();
      final reply = Completer<String>();
      session.modeService = (_, service) async {
        services.add(service);
        if (service == 'tcpip:5555') {
          requested.complete();
          return reply.future;
        }
        return 'restarting in USB mode';
      };
      await session.connect('127.0.0.1', 37891, publish: false);
      final switching = session.enableFixedTcp();
      final failed = expectLater(switching, throwsStateError);
      await requested.future;
      await session.disconnect();
      reply.complete('restarting in TCP mode port: 5555');
      await failed;
      expect(services.where((service) => service == 'usb:').length, 2);
      expect(session.connected, false);
      expect(platform.states.any((state) => state['connected'] == true), false);
    },
  );

  test('trusted fixed listener is reused on mobile data without Settings bootstrap', () async {
    platform.wifi = false;
    final flow = AutopairFlow(
      device: platform,
      session: session,
      events: platform,
    );
    expect(await flow.run(), isA<AutopairSuccess>());
    expect(session.fixedTcp, true);
    expect(platform.calls, isNot(contains('autopair.start')));
    expect(platform.methodCalls, isNot(contains('network.wifiAssociated')));
    expect(services, isEmpty);
    expect(flow.state.completed, isNot(contains(AutopairStage.devOptions)));
  });

  test('unpaired mobile-data setup attempts Settings and preserves its actual failure', () async {
    platform.storedIdentity = null;
    platform.wifi = false;
    final flow = AutopairFlow(
      device: platform,
      session: session,
      events: platform,
    );
    final pending = flow.run();
    await pumpEventQueue();
    expect(platform.calls, contains('autopair.start'));
    platform.emit({
      'type': 'error',
      'error': 'WIRELESS_DEBUGGING_NOT_ENABLED',
      'treeDump': 'Use wireless debugging checked=false',
    });
    final result = await pending;
    expect(result, isA<AutopairFailure>());
    expect(
      (result as AutopairFailure).message,
      contains('WIRELESS_DEBUGGING_NOT_ENABLED'),
    );
    expect((result).treeDump, contains('checked=false'));
    expect(platform.methodCalls, isNot(contains('identity.write')));
    expect(connectedPorts, isEmpty);
  });

  test('listener absent after reboot attempts Settings instead of refusing mobile data', () async {
    platform.wifi = false;
    session.establish = (_) async => 'Connection refused';
    final flow = AutopairFlow(
      device: platform,
      session: session,
      events: platform,
    );
    final pending = flow.run();
    await pumpEventQueue();
    expect(platform.calls, contains('autopair.start'));
    platform.emit({'type': 'error', 'error': 'WIRELESS_DEBUGGING_NOT_ENABLED'});
    expect(await pending, isA<AutopairFailure>());
    expect(flow.state.error, contains('WIRELESS_DEBUGGING_NOT_ENABLED'));
    expect(session.connected, false);
  });

  test('mobile-data setup reaches fixed readiness when native pairing is actually available', () async {
    platform.storedIdentity = null;
    platform.wifi = false;
    final flow = AutopairFlow(
      device: platform,
      session: session,
      events: platform,
    );
    final pending = flow.run();
    await pumpEventQueue();
    platform.emit({
      'type': 'credentials',
      'host': '127.0.0.1',
      'pairingPort': 41765,
      'code': '123456',
    });
    platform.emit({
      'type': 'connectionPort',
      'host': '127.0.0.1',
      'port': 37891,
    });
    expect(await pending, isA<AutopairSuccess>());
    expect(session.fixedTcp, true);
    expect(services, ['tcpip:5555']);
    expect(platform.calls, contains('autopair.start'));
    expect(
      platform.logs,
      contains(
        'SETUP_WIFI_ASSOCIATED=false; ATTEMPTING_VERIFIED_SETTINGS_SETUP',
      ),
    );
    expect(
      platform.states
          .where((state) => state['connected'] == true)
          .single['port'],
      5555,
    );
  });

  test(
    'USB restart acknowledgment cannot conceal a listener that remains open',
    () async {
      await session.connectForMobile('127.0.0.1', 37891);
      session.tcpPortOpen = () async => true;
      await session.disconnect();
      expect(services.last, 'usb:');
      expect(
        platform.logs.any((line) => line.startsWith('ADB_TCP_STOP=UNKNOWN:')),
        true,
      );
      expect(platform.logs, isNot(contains('ADB_TCP_STOP=VERIFIED_CLOSED')));
    },
  );

  test(
    'listener closure is verified even if restart acknowledgment is lost',
    () async {
      await session.connectForMobile('127.0.0.1', 37891);
      session.modeService = (_, service) async =>
          throw StateError('restart EOF');
      await session.disconnect();
      expect(platform.logs, contains('ADB_TCP_STOP=VERIFIED_CLOSED'));
      expect(session.connected, false);
    },
  );

  test(
    'unsupported mode service is rejected before opening any transport',
    () async {
      final connection = AdbConnection(
        '127.0.0.1',
        5555,
        await session.identity.load(),
      );
      await expectLater(
        requestAdbService(connection, 'shell:tcpip 5555'),
        throwsArgumentError,
      );
    },
  );
}
