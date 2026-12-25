import 'dart:io';

/// Validation for the manual pairing fields.
///
/// This exists because of a real field failure: the tester typed the
/// **connection** port where the **pairing** port belonged, and because nothing
/// rejected that, `flutter_adb` opened a socket to a port that was never a
/// pairing port and died with `SocketException: Broken pipe`.
///
/// Rules enforced here:
///  - Both ports must be integers in 1..65535.
///  - The pairing port and the connection port must **differ**. They are always
///    different numbers on Android, and treating them as interchangeable is the
///    single most common way to break pairing.
///  - Values are never carried over from a previous attempt.
class PairingValidation {
  const PairingValidation({required this.ok, this.message, this.hint});

  final bool ok;

  /// Short error suitable for an inline field message.
  final String? message;

  /// Optional longer explanation.
  final String? hint;

  static const PairingValidation valid = PairingValidation(ok: true);

  static PairingValidation fail(String message, {String? hint}) =>
      PairingValidation(ok: false, message: message, hint: hint);
}

/// The three values a user must read off the phone.
class PairingFields {
  const PairingFields({
    required this.host,
    required this.pairingPort,
    required this.code,
    required this.connectionPort,
  });

  final String host;
  final String pairingPort;
  final String code;
  final String connectionPort;

  /// Empty everywhere: the state a freshly opened pairing screen must start in.
  static const PairingFields empty = PairingFields(
    host: '',
    pairingPort: '',
    code: '',
    connectionPort: '',
  );

  PairingFields copyWith({
    String? host,
    String? pairingPort,
    String? code,
    String? connectionPort,
  }) => PairingFields(
    host: host ?? this.host,
    pairingPort: pairingPort ?? this.pairingPort,
    code: code ?? this.code,
    connectionPort: connectionPort ?? this.connectionPort,
  );
}

/// Parses and validates the pairing inputs.
///
/// Kept as pure functions so the exact rules are unit-testable without a device.
class PairingInputs {
  /// Strips what people actually paste: spaces, and the `:port` suffix that
  /// appears when they copy "192.168.1.20:37000" wholesale.
  static String normaliseHost(String raw) {
    var value = raw.trim();
    // Drop a scheme if pasted from a browser.
    value = value.replaceFirst(RegExp(r'^[a-zA-Z]+://'), '');
    // A bare IPv4 with ":port" -> keep only the address.
    final match = RegExp(r'^(\d{1,3}(?:\.\d{1,3}){3}):\d{1,5}$')
        .firstMatch(value);
    if (match != null) value = match.group(1)!;
    // A trailing slash or path.
    value = value.split('/').first;
    return value.trim();
  }

  /// Parses a port, returning null when it is not a usable port number.
  static int? parsePort(String raw) {
    final value = raw.trim();
    if (value.isEmpty) return null;
    if (!RegExp(r'^\d{1,5}$').hasMatch(value)) return null;
    final port = int.tryParse(value);
    if (port == null || port < 1 || port > 65535) return null;
    return port;
  }

  /// The six-digit Wi-Fi pairing code.
  static bool isValidCode(String raw) =>
      RegExp(r'^\d{6}$').hasMatch(raw.trim());

  /// Validates the whole set. Checks the host, both ports, the code, and — most
  /// importantly — that the two ports are not the same number.
  static PairingValidation validate(PairingFields fields) {
    final host = normaliseHost(fields.host);
    if (host.isEmpty) {
      return PairingValidation.fail('Enter the phone IP address');
    }
    if (InternetAddress.tryParse(host) == null) {
      return PairingValidation.fail(
        'That is not a valid IP address',
        hint: 'It looks like 192.168.1.20 — no http:// and no port on the end.',
      );
    }

    final pairing = parsePort(fields.pairingPort);
    final connection = parsePort(fields.connectionPort);

    if (fields.pairingPort.trim().isEmpty) {
      return PairingValidation.fail('Enter the 5-digit pairing port');
    }
    if (pairing == null) {
      return PairingValidation.fail(
        'Pairing port must be a number from 1 to 65535',
      );
    }
    if (fields.connectionPort.trim().isEmpty) {
      return PairingValidation.fail('Enter the connection port');
    }
    if (connection == null) {
      return PairingValidation.fail(
        'Connection port must be a number from 1 to 65535',
      );
    }

    // The failure that actually happened in the field.
    if (pairing == connection) {
      return PairingValidation.fail(
        'The pairing port and the connection port cannot be the same',
        hint:
            'The pairing port is the 5-digit number inside the "Pair device '
            'with pairing code" popup. The connection port is the different '
            'number on the main Wireless debugging screen.',
      );
    }

    if (!isValidCode(fields.code)) {
      return PairingValidation.fail(
        'Enter the 6-digit pairing code from the popup',
      );
    }
    return PairingValidation.valid;
  }
}

/// Turns a raw pairing exception into an instruction the user can act on.
///
/// `Broken pipe` is what `flutter_adb` reports when it connects to a port that
/// is not a live pairing port — almost always a stale port from an earlier
/// attempt, or the connection port used in its place.
String explainPairingError(Object error) {
  final text = error.toString();
  if (text.contains('Broken pipe') || text.contains('errno = 32')) {
    return 'Pairing port expired or wrong. Reopen "Pair device with pairing '
        'code", use the NEW 5-digit pairing port and NEW 6-digit code, and tap '
        'Pair within 60 seconds. Do not use the main connection port as the '
        'pairing port.';
  }
  if (text.contains('Connection refused') || text.contains('errno = 111')) {
    return 'Nothing is listening on that port. Check that Wireless debugging is '
        'still ON and that you are using the port from the main Wireless '
        'debugging screen.';
  }
  if (text.contains('No route to host') || text.contains('errno = 113')) {
    return 'The phone could not reach that address. Make sure Wi-Fi is ON and '
        'that no VPN is active.';
  }
  if (text.contains('timed out') || text.contains('TimeoutException')) {
    return 'Pairing timed out. The popup may have expired — reopen it and use '
        'the fresh port and code.';
  }
  if (text.contains('pairing failed')) {
    return 'Pairing was rejected. Reopen "Pair device with pairing code" and '
        'use the new port and code; the old ones stop working as soon as the '
        'popup closes.';
  }
  return text;
}
