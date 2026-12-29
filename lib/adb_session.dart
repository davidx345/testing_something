import 'dart:async';
import 'dart:io';

import 'package:flutter_adb/flutter_adb.dart';

import 'adb_identity.dart';
import 'pairing_runner.dart';
import 'platform_api.dart';
import 'shell_bridge.dart';

/// Performs the real pairing exchange so [AdbSession] and the auto-pair flow
/// share one code path (and one cancellation model). Tests inject a fake.
abstract class PairingTransport {
  Future<PairingOutcome> pair(
    String host,
    int port,
    String code,
    AdbCrypto crypto,
  );

  void cancel();
}

class _IsolatePairingTransport implements PairingTransport {
  _IsolatePairingTransport(this._runner);
  final PairingRunner _runner;

  @override
  Future<PairingOutcome> pair(
    String host,
    int port,
    String code,
    AdbCrypto crypto,
  ) => _runner.pair(host, port, code, crypto);

  @override
  void cancel() => _runner.cancel();
}

/// Opens the ADB connection and verifies it, returning the live bridge. Tests
/// inject a replacement, which is how `SHELL_CONNECTED=true` is proven to be
/// unreachable without a verified shell.
typedef ShellEntry = Future<ShellBridge> Function(AdbConnection connection);

/// Establishes the raw ADB transport for [connection].
///
/// Returns `null` on success, or a diagnostic line on failure. Injectable so a
/// test can exercise the whole connect/verify state machine without a socket.
typedef TransportEstablish = Future<String?> Function(AdbConnection connection);

/// Reports whether the transport for [connection] is still live.
///
/// Defaults to [AdbConnection.connected]; injectable for the same reason as
/// [TransportEstablish].
typedef TransportAlive = bool Function(AdbConnection connection);

/// The one and only shell verification command. `SHELL_CONNECTED` may only
/// become true after this returns exit code 0 with this exact output line.
const String shellVerificationCommand = 'echo SHELL_OK';
const String shellVerificationMarker = 'SHELL_OK';

class AdbSession {
  AdbSession(this.platform, this.onChanged, {PairingTransport? pairing})
    : identity = AdbIdentity(platform),
      _pairing = pairing ?? _IsolatePairingTransport(PairingRunner()) {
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
  final PairingTransport _pairing;
  AdbConnection? _connection;

  /// Opens the ADB connection and verifies it. Defaults to [openAndVerify];
  /// injectable so a test can prove that `connected` is gated on the marker.
  ShellEntry entry = openAndVerify;

  /// Establishes the ADB transport. Defaults to [establishTransport].
  TransportEstablish establish = establishTransport;

  /// Checks transport liveness. Defaults to the real connection state.
  TransportAlive alive = _defaultAlive;

  static bool _defaultAlive(AdbConnection connection) => connection.connected;

  /// Values that a *failed* auto-pair attempt legitimately detected, offered to
  /// Manual Setup as prefill. The pairing code is never included here: a code
  /// is single-use and must be re-read from the phone.
  String? manualHost;
  int? manualPairingPort;
  int? manualConnectionPort;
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

  /// Runs only the pairing exchange, leaving the connection untouched. Used by
  /// the auto-pair flow, which must confirm the pairing dialog natively before
  /// opening the connection port.
  Future<void> pair(
    String host,
    int pairPort,
    String code, {
    bool disconnectFirst = true,
  }) async {
    validate(host, pairPort);
    if (!RegExp(r'^[0-9]{6}$').hasMatch(code)) {
      throw ArgumentError('Enter the six-digit pairing code');
    }
    if (disconnectFirst) await disconnect();
    final generation = _generation;
    await platform.log('PAIRING_MODE=FLUTTER_ADB');
    final crypto = await identity.load();
    if (generation != _generation) throw StateError('PAIRING_CANCELLED');
    final paired = await _pairing.pair(host, pairPort, code, crypto);
    if (!paired.success) {
      throw StateError(paired.error ?? 'AdbPairing.pair returned false');
    }
    if (generation != _generation) throw StateError('PAIRING_CANCELLED');
    await platform.log('PAIRED=true');
    await platform.log('PAIR_OK=true');
  }

  Future<void> pairAndConnect(
    String host,
    int pairPort,
    String code,
    int connectPort,
  ) async {
    validate(host, connectPort);
    // Reject the failure that was actually observed in the field: the connection
    // port supplied where the pairing port belongs. Without this, flutter_adb
    // connects to a port that was never a pairing port and dies with
    // "Broken pipe", which tells the user nothing.
    if (pairPort == connectPort) {
      throw ArgumentError(
        'The pairing port and the connection port cannot be the same '
        '($pairPort). The pairing port is the 5-digit number inside the "Pair '
        'device with pairing code" popup; the connection port is the different '
        'number on the main Wireless debugging screen.',
      );
    }
    await pair(host, pairPort, code);
    await connect(host, connectPort);
  }

  Future<void> connect(String host, int port) async {
    validate(host, port);
    await disconnect();
    final generation = _generation;
    final crypto = await identity.load();
    if (generation != _generation) throw StateError('CONNECT_CANCELLED');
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
      final diagnostic = await establish(candidate);
      if (diagnostic != null) throw StateError(diagnostic);
      bridge = await entry(candidate);
      if (generation != _generation || !alive(candidate)) {
        throw StateError('CONNECT_CANCELLED');
      }
      connected = true;
      await platform.call<void>('shell.state', {'connected': true});
      if (!connected || !alive(candidate)) {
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
      await platform.log('CONNECT_FAILED: $error');
      Error.throwWithStackTrace(error, stack);
    }
  }

  /// The production [TransportEstablish]: TCP connect plus the ADB handshake,
  /// with verbose output filtered down to real diagnostics. Returns `null` on
  /// success or a diagnostic line on failure.
  static Future<String?> establishTransport(AdbConnection candidate) async {
    String? diagnostic;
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
      return diagnostic ??
          'AdbConnection.connect returned false without an error diagnostic';
    }
    return null;
  }

  /// The production [ShellEntry]: attach the shell bridge, then prove the
  /// channel is really usable. `connected` stays false unless the verification
  /// command returns exit code 0 with the exact marker line.
  static Future<ShellBridge> openAndVerify(AdbConnection candidate) async {
    final bridge = ShellBridge(candidate);
    await bridge.open().timeout(const Duration(seconds: 12));
    final check = await bridge.exec(shellVerificationCommand);
    if (check.exitCode != 0 ||
        !check.output
            .split(RegExp(r'\r?\n'))
            .any((line) => line.trim() == shellVerificationMarker)) {
      throw StateError(
        'ADB connection did not return the shell verification marker',
      );
    }
    return bridge;
  }

  Future<void> disconnect() => _disconnectFuture ??= _disconnect();

  Future<void> _disconnect() async {
    _disconnecting = true;
    _generation++;
    connected = false;
    _pairing.cancel();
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
