import 'dart:async';
import 'dart:io';

import 'package:flutter_adb/flutter_adb.dart';

import 'adb_identity.dart';
import 'pairing_runner.dart';
import 'platform_api.dart';
import 'shell_bridge.dart';

class AdbSession {
  AdbSession(this.platform, this.onChanged) : identity = AdbIdentity(platform) {
    PlatformApi.shell.setMethodCallHandler((call) async {
      if (call.method == 'disconnect') {
        await disconnect();
        return null;
      }
      if (call.method == 'exec') {
        if (!connected) throw StateError('ADB shell is not verified connected');
        final command = (call.arguments as Map)['command'] as String;
        return (await bridge!.exec(command)).toMap();
      }
      throw UnsupportedError('Unknown shell method: ${call.method}');
    });
  }
  final PlatformApi platform;
  final void Function() onChanged;
  final AdbIdentity identity;
  final pairing = PairingRunner();
  AdbConnection? _connection;
  StreamSubscription<bool>? _state;
  ShellBridge? bridge;
  bool connected = false;
  bool _disconnecting = false;
  Future<void>? _disconnectFuture;
  int _generation = 0;

  static void validate(String host, int port) {
    if (InternetAddress.tryParse(host) == null || port < 1 || port > 65535) {
      throw ArgumentError('Enter the phone IP address and a port from 1–65535');
    }
  }

  Future<bool> tap(int displayId, int x, int y) async {
    if (displayId < 0 || x < 0 || y < 0) throw ArgumentError('Invalid tap');
    if (await platform.call<bool>('gesture.tap', {
          'displayId': displayId,
          'x': x,
          'y': y,
        }) ==
        true) {
      return true;
    }
    if (!connected) {
      throw StateError('Accessibility tap rejected and ADB is disconnected');
    }
    await platform.log('ADB_INPUT_FALLBACK');
    return (await bridge!.exec('input -d $displayId tap $x $y')).exitCode == 0;
  }

  Future<bool> typeText(int displayId, String viewId, String text) async {
    final arguments = <String, Object?>{
      'displayId': displayId,
      'viewId': viewId,
      'text': text,
    };
    Future<bool> permitted() async {
      final state = await platform.call<Map<dynamic, dynamic>>(
        'text.inspect',
        arguments,
      );
      if (state?['allowed'] != true) {
        throw StateError(state?['reason'] ?? 'Text target is not permitted');
      }
      return state?['focused'] == true;
    }

    await permitted();
    if (await platform.call<bool>('text.type', arguments) == true) return true;
    if (!connected || !await permitted()) {
      throw StateError('No permitted focused text target for shell fallback');
    }
    await platform.log('ADB_TEXT_FALLBACK');
    final escaped = "'${text.replaceAll("'", "'\\''").replaceAll(' ', '%s')}'";
    return (await bridge!.exec('input -d $displayId text $escaped')).exitCode ==
        0;
  }

  Future<void> pairAndConnect(
    String host,
    int pairPort,
    String code,
    int connectPort,
  ) async {
    validate(host, pairPort);
    validate(host, connectPort);
    if (!RegExp(r'^[0-9]{6}$').hasMatch(code)) {
      throw ArgumentError('Enter the six-digit pairing code');
    }
    await disconnect();
    final generation = _generation;
    await platform.log('PAIRING_MODE=FLUTTER_ADB');
    final crypto = await identity.load();
    if (generation != _generation) throw StateError('PAIRING_CANCELLED');
    final paired = await pairing.pair(host, pairPort, code, crypto);
    if (!paired.success) {
      throw StateError(paired.error ?? 'AdbPairing.pair returned false');
    }
    if (generation != _generation) throw StateError('PAIRING_CANCELLED');
    await platform.log('PAIRED=true');
    await connect(host, connectPort);
  }

  Future<void> connect(String host, int port) async {
    validate(host, port);
    await disconnect();
    final generation = _generation;
    final crypto = await identity.load();
    if (generation != _generation) throw StateError('CONNECT_CANCELLED');
    String? diagnostic;
    final candidate = AdbConnection(host, port, crypto, verbose: true);
    _connection = candidate;
    _state = candidate.onConnectionChanged.listen((value) {
      if (!value && !_disconnecting && identical(_connection, candidate)) {
        _generation++;
        connected = false;
        onChanged();
        unawaited(platform.call<void>('shell.state', {'connected': false}));
      }
    });
    try {
      final ready = await runZoned<Future<bool>>(
        () => candidate.connect(),
        zoneSpecification: ZoneSpecification(
          print: (self, parent, zone, line) {
            if (line.startsWith('Failed to connect to ADB:') ||
                line.startsWith('TLS handshake failed:') ||
                line.startsWith('Error sending adb data:')) {
              diagnostic = line;
            }
          },
        ),
      ).timeout(const Duration(seconds: 15));
      if (!ready) {
        throw StateError(
          diagnostic ?? 'AdbConnection.connect returned false without an error diagnostic',
        );
      }
      bridge = ShellBridge(candidate);
      await bridge!.open().timeout(const Duration(seconds: 12));
      final check = await bridge!.exec('echo __AMBIENT_SHELL_OK__');
      if (check.exitCode != 0 ||
          !check.output
              .split(RegExp(r'\r?\n'))
              .any((line) => line.trim() == '__AMBIENT_SHELL_OK__')) {
        throw StateError(
          'ADB connection did not return the shell verification marker',
        );
      }
      if (generation != _generation || !candidate.connected) {
        throw StateError('CONNECT_CANCELLED');
      }
      connected = true;
      await platform.call<void>('shell.state', {'connected': true});
      if (!connected || !candidate.connected) {
        throw StateError(
          'ADB disconnected while attaching the native shell bridge',
        );
      }
      await platform.log('SHELL_CONNECTED=true');
      onChanged();
    } catch (error, stack) {
      try {
        await disconnect();
      } catch (cleanup) {
        await platform.log('DISCONNECT_FAILED: $cleanup');
      }
      await platform.log('CONNECT_FAILED: ${diagnostic ?? error.toString()}');
      Error.throwWithStackTrace(
        diagnostic == null ? error : StateError(diagnostic!),
        stack,
      );
    }
  }

  Future<void> disconnect() => _disconnectFuture ??= _disconnect();

  Future<void> _disconnect() async {
    _disconnecting = true;
    _generation++;
    connected = false;
    pairing.cancel();
    final state = _state;
    final shell = bridge;
    final connection = _connection;
    _state = null;
    bridge = null;
    _connection = null;
    try {
      try {
        await state?.cancel();
        await shell?.close();
      } finally {
        await connection?.disconnect();
      }
    } finally {
      try {
        await platform.call<void>('shell.state', {'connected': false});
      } finally {
        _disconnecting = false;
        _disconnectFuture = null;
        onChanged();
      }
    }
  }
}
