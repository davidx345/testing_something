/// Pure-Dart, side-effect-free definition of the `ambient/autopair` platform
/// contract.
///
/// Everything in this file is deliberately free of Flutter, channel and
/// network dependencies so it can be exercised by plain unit tests. The Kotlin
/// side (task-1) owns the canonical accessibility-node parsing; this file is a
/// *defensive* Dart-side normalizer/validator: it accepts only opaque, already
/// extracted values and rejects malformed payloads before any of them reach
/// `AdbPairing` / `AdbConnection`.
library;

/// The pairing code must never be logged. Every UI/log rendering path goes
/// through [redactCode] (or an equivalent constant-width mask).
const String redactedCode = '******';

/// Replaces a pairing code with a fixed-width mask. A `null` or empty code
/// renders as an empty string so half-finished states stay readable.
String redactCode(String? code) =>
    (code == null || code.isEmpty) ? '' : redactedCode;

/// The only accepted IPv4 shape: four decimal octets, 0-255, no leading zeros.
final RegExp _ipv4 = RegExp(
  r'^((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\.){3}'
  r'(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])$',
);

/// A six-digit pairing code. Anchored: mixed text such as `"12 34 56"` or
/// `"code 1234567"` must not be accepted.
final RegExp _sixDigits = RegExp(r'^[0-9]{6}$');

/// True when [value] is a dotted-quad IPv4 address with no surrounding space.
bool isValidHost(String? value) => value != null && _ipv4.hasMatch(value);

/// True when [value] is exactly six decimal digits.
bool isValidPairingCode(String? value) =>
    value != null && _sixDigits.hasMatch(value);

/// True for a usable TCP port. Port `0` is rejected: it can never be a real
/// adbd pairing or connection port and usually means "missing" upstream.
bool isValidPort(Object? value) => value is int && value >= 1 && value <= 65535;

/// Raised when a platform payload does not satisfy the contract. The message is
/// always safe to show and to log (no code, no credentials).
class AutopairContractError extends FormatException {
  AutopairContractError(super.message);

  @override
  String toString() => 'AutopairContractError: $message';
}

/// Credentials for the *pairing* port, as handed over by the native side.
///
/// [toString] and [debugLabel] are guaranteed code-free.
class PairingCredentials {
  const PairingCredentials({
    required this.host,
    required this.pairingPort,
    required this.code,
  });

  final String host;
  final int pairingPort;
  final String code;

  /// Safe to log: the code is replaced with a fixed-width mask.
  String get debugLabel => '$host:$pairingPort code=${redactCode(code)}';

  @override
  String toString() => 'PairingCredentials($debugLabel)';

  /// `==`/`hashCode` intentionally compare the code as well, so tests can
  /// assert exact round-trips. Never print the result of this object.
  @override
  bool operator ==(Object other) =>
      other is PairingCredentials &&
      other.host == host &&
      other.pairingPort == pairingPort &&
      other.code == code;

  @override
  int get hashCode => Object.hash(host, pairingPort, code);
}

/// Builds [PairingCredentials] from a raw platform map, rejecting anything
/// malformed. Accepts `int` and integral `num` ports (Android may hand back a
/// `Long`), but never accepts a stringified port or a malformed code.
PairingCredentials parseCredentials(Map<Object?, Object?> message) {
  final host = message['host'];
  final port = message['pairingPort'];
  final code = message['code'];
  if (host is! String || !isValidHost(host)) {
    throw AutopairContractError('credentials.host is not a valid IPv4 address');
  }
  final parsedPort = _asPort(port);
  if (parsedPort == null) {
    throw AutopairContractError('credentials.pairingPort is not 1-65535');
  }
  if (code is! String || !isValidPairingCode(code)) {
    throw AutopairContractError('credentials.code is not exactly six digits');
  }
  return PairingCredentials(host: host, pairingPort: parsedPort, code: code);
}

/// The `IP address & Port` value used by the *connection* socket.
class ConnectionEndpoint {
  const ConnectionEndpoint({required this.host, required this.port});

  final String host;
  final int port;

  String get label => '$host:$port';

  @override
  String toString() => 'ConnectionEndpoint($label)';
}

/// Builds [ConnectionEndpoint] from a raw platform map, rejecting anything
/// malformed. This is the only place the connection port is accepted from, so
/// a pairing port can never be silently reused as a connection port.
ConnectionEndpoint parseConnectionPort(Map<Object?, Object?> message) {
  final host = message['host'];
  final port = message['port'];
  if (host is! String || !isValidHost(host)) {
    throw AutopairContractError(
      'connectionPort.host is not a valid IPv4 address',
    );
  }
  final parsedPort = _asPort(port);
  if (parsedPort == null) {
    throw AutopairContractError('connectionPort.port is not 1-65535');
  }
  return ConnectionEndpoint(host: host, port: parsedPort);
}

int? _asPort(Object? value) {
  if (value is int && isValidPort(value)) return value;
  if (value is num &&
      value == value.roundToDouble() &&
      isValidPort(value.toInt())) {
    return value.toInt();
  }
  return null;
}

/// Progress steps emitted by the native auto-pair coordinator.
///
/// The canonical wire names are the ones `AutoPairCoordinator.Step` actually
/// emits in Kotlin: `DEV_OPTIONS_ENABLING`, `WIRELESS_DEBUGGING`,
/// `READING_CODE`, `WAITING_FOR_DART`, `CONNECTION_PORT`, `DONE`.
///
/// Note the first name: task-2's written spec said `ENABLING_DEV_OPTIONS`, but
/// the shipped Kotlin (confirmed in
/// `pairing/AutoPairCoordinator.kt:45-50` and `platform/AmbientPlugin.kt:60`)
/// emits `DEV_OPTIONS_ENABLING`. [fromWire] accepts *both* spellings so a
/// mismatch can never turn a live setup run into a decoding crash.
enum AutopairStep {
  enablingDevOptions('DEV_OPTIONS_ENABLING', 'Enabling dev options'),
  wirelessDebugging('WIRELESS_DEBUGGING', 'Wireless debugging'),
  readingCode('READING_CODE', 'Reading code'),
  waitingForDart('WAITING_FOR_DART', 'Pairing'),
  connectionPort('CONNECTION_PORT', 'Connecting'),
  done('DONE', 'Ready');

  const AutopairStep(this.wireName, this.label);

  /// The exact string on the event channel.
  final String wireName;

  /// The user-visible status line. Contains no secret material.
  final String label;

  /// Legacy spelling from the written spec. Accepted on input only; never
  /// emitted. Kept so a Kotlin/Dart version skew degrades to a working flow
  /// instead of a hard failure.
  static const String legacyEnablingDevOptions = 'ENABLING_DEV_OPTIONS';

  /// Maps a raw wire value to a step, or `null` when the name is unknown.
  static AutopairStep? fromWire(Object? value) {
    if (value is! String) return null;
    if (value == legacyEnablingDevOptions) {
      return AutopairStep.enablingDevOptions;
    }
    for (final step in AutopairStep.values) {
      if (step.wireName == value) return step;
    }
    return null;
  }
}

/// A fully decoded `ambient/autopair` event.
sealed class AutopairEvent {
  const AutopairEvent();

  /// Decodes one raw event payload.
  ///
  /// Throws [AutopairContractError] for unknown `type` values, for unknown step
  /// names, and for malformed credentials/connection-port payloads. Callers are
  /// expected to surface the message and fall back to manual setup rather than
  /// guessing.
  static AutopairEvent decode(Object? raw) {
    if (raw is! Map) {
      throw AutopairContractError('Autopair event is not a map');
    }
    final message = Map<Object?, Object?>.from(raw);
    final type = message['type'];
    switch (type) {
      case 'step':
        final step = AutopairStep.fromWire(message['step']);
        if (step == null) {
          throw AutopairContractError(
            'Unknown autopair step: ${message['step']}',
          );
        }
        return AutopairStepEvent(step);
      case 'credentials':
        return AutopairCredentialsEvent(parseCredentials(message));
      case 'connectionPort':
        return AutopairConnectionPortEvent(parseConnectionPort(message));
      case 'requiresUserAction':
        final instruction = message['instruction'];
        if (instruction is! String || instruction.trim().isEmpty) {
          throw AutopairContractError(
            'requiresUserAction event has no instruction text',
          );
        }
        return AutopairRequiresUserActionEvent(instruction.trim());
      case 'error':
        final error = message['error'];
        if (error is! String || error.trim().isEmpty) {
          throw AutopairContractError('error event has no error text');
        }
        final dump = message['treeDump'];
        return AutopairErrorEvent(
          error.trim(),
          treeDump: dump is String && dump.isNotEmpty ? dump : null,
        );
      default:
        throw AutopairContractError('Unknown autopair event type: $type');
    }
  }
}

/// `{type:'step', step:...}`.
final class AutopairStepEvent extends AutopairEvent {
  const AutopairStepEvent(this.step);
  final AutopairStep step;
}

/// `{type:'credentials', host, pairingPort, code}`.
final class AutopairCredentialsEvent extends AutopairEvent {
  const AutopairCredentialsEvent(this.credentials);
  final PairingCredentials credentials;
}

/// `{type:'connectionPort', host, port}`.
final class AutopairConnectionPortEvent extends AutopairEvent {
  const AutopairConnectionPortEvent(this.endpoint);
  final ConnectionEndpoint endpoint;
}

/// `{type:'requiresUserAction', instruction}`.
final class AutopairRequiresUserActionEvent extends AutopairEvent {
  const AutopairRequiresUserActionEvent(this.instruction);

  /// The exact instruction text from the platform. Displayed verbatim.
  final String instruction;
}

/// `{type:'error', error, treeDump?}`.
final class AutopairErrorEvent extends AutopairEvent {
  const AutopairErrorEvent(this.error, {this.treeDump});

  final String error;

  /// Defensive, already-redacted node-tree dump supplied by the native side.
  /// Kept as opaque text; never parsed here.
  final String? treeDump;
}

/// Removes code-like sequences from free text before it is displayed or logged.
///
/// The native side redacts its own dump, but the pairing code could also leak
/// through an instruction or an error string. Every standalone six-digit
/// sequence is masked. Composed with [redactCode] this is belt-and-braces.
String scrubSecrets(String text) =>
    text.replaceAll(RegExp(r'(?<![0-9])[0-9]{6}(?![0-9])'), redactedCode);

/// Validates a manual-setup entry set. Returns `null` when valid, otherwise a
/// user-facing message. Used by both the auto-pair fallback and the manual UI so
/// the two can never disagree.
String? validateManualEntry({
  required String host,
  required int? pairingPort,
  required String code,
  required bool needsCode,
}) {
  if (!isValidHost(host)) {
    return 'Enter the phone IP address, for example 192.168.1.20';
  }
  if (!isValidPort(pairingPort)) return 'Enter a pairing port from 1-65535';
  if (needsCode && !isValidPairingCode(code)) {
    return 'Enter the six-digit pairing code';
  }
  return null;
}
