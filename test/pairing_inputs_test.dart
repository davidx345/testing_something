import 'package:ambient_android/pairing_inputs.dart';
import 'package:ambient_android/pairing_screen_reader.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  group('port validation', () {
    test('rejects the values that actually caused a field failure', () {
      // The tester put the connection port in the pairing port field.
      final result = PairingInputs.validate(
        const PairingFields(
          host: '192.168.100.10',
          pairingPort: '35499',
          code: '123456',
          connectionPort: '35499',
        ),
      );
      expect(result.ok, isFalse);
      expect(result.message, contains('cannot be the same'));
      expect(result.hint, contains('Pair device with pairing code'));
    });

    test('accepts two different ports', () {
      final result = PairingInputs.validate(
        const PairingFields(
          host: '192.168.1.20',
          pairingPort: '36226',
          code: '445566',
          connectionPort: '35499',
        ),
      );
      expect(result.ok, isTrue);
    });

    test('rejects 0, >65535, empty and non-numeric ports', () {
      for (final bad in ['0', '65536', '99999', '', 'abc', '12 3', '-1']) {
        final result = PairingInputs.validate(
          PairingFields(
            host: '192.168.1.20',
            pairingPort: bad,
            code: '123456',
            connectionPort: '35499',
          ),
        );
        expect(
          result.ok,
          isFalse,
          reason: 'pairing port "$bad" must be rejected',
        );
      }
      for (final bad in ['0', '65536', '', 'xyz']) {
        final result = PairingInputs.validate(
          PairingFields(
            host: '192.168.1.20',
            pairingPort: '36226',
            code: '123456',
            connectionPort: bad,
          ),
        );
        expect(
          result.ok,
          isFalse,
          reason: 'connection port "$bad" must be rejected',
        );
      }
    });

    test('parsePort accepts the boundaries and rejects outside them', () {
      expect(PairingInputs.parsePort('1'), 1);
      expect(PairingInputs.parsePort('65535'), 65535);
      expect(PairingInputs.parsePort('0'), isNull);
      expect(PairingInputs.parsePort('65536'), isNull);
      expect(PairingInputs.parsePort(''), isNull);
    });

    test('rejects a bad code and a bad host', () {
      expect(
        PairingInputs.validate(
          const PairingFields(
            host: '192.168.1.20',
            pairingPort: '36226',
            code: '12345',
            connectionPort: '35499',
          ),
        ).message,
        contains('6-digit'),
      );
      expect(
        PairingInputs.validate(
          const PairingFields(
            host: 'not-an-ip',
            pairingPort: '36226',
            code: '123456',
            connectionPort: '35499',
          ),
        ).message,
        contains('not a valid IP'),
      );
      expect(
        PairingInputs.validate(PairingFields.empty).message,
        contains('IP address'),
      );
    });

    test('normaliseHost strips schemes, ports and paths', () {
      expect(PairingInputs.normaliseHost('192.168.1.20'), '192.168.1.20');
      expect(PairingInputs.normaliseHost('  192.168.1.20  '), '192.168.1.20');
      expect(PairingInputs.normaliseHost('192.168.1.20:37000'), '192.168.1.20');
      expect(
        PairingInputs.normaliseHost('http://192.168.1.20'),
        '192.168.1.20',
      );
      expect(PairingInputs.normaliseHost('192.168.1.20/'), '192.168.1.20');
    });
  });

  group('broken pipe message', () {
    test('gives the exact instruction for a stale pairing port', () {
      final message = explainPairingError(
        'Bad state: pairing failed: SocketException: Broken pipe (errno = 32), '
        'address = 192.168.100.10, port = 36226',
      );
      expect(message, contains('expired or wrong'));
      expect(message, contains('NEW 5-digit pairing port'));
      expect(message, contains('within 60 seconds'));
      expect(message, contains('Do not use the main connection port'));
    });

    test('maps other common socket failures to actionable text', () {
      expect(
        explainPairingError(
          'SocketException: Connection refused (errno = 111)',
        ),
        contains('Nothing is listening'),
      );
      expect(
        explainPairingError('SocketException: No route to host (errno = 113)'),
        contains('Wi-Fi'),
      );
      expect(
        explainPairingError('TimeoutException after 0:00:30'),
        contains('timed out'),
      );
    });

    test('unknown errors are passed through rather than replaced', () {
      expect(
        explainPairingError('weird unexpected thing'),
        'weird unexpected thing',
      );
    });
  });

  group('fresh state never reuses stale values', () {
    test('empty is blank in every field', () {
      expect(PairingFields.empty.host, isEmpty);
      expect(PairingFields.empty.pairingPort, isEmpty);
      expect(PairingFields.empty.code, isEmpty);
      expect(PairingFields.empty.connectionPort, isEmpty);
    });

    test('copyWith can deliberately blank a field', () {
      const start = PairingFields(
        host: '192.168.1.20',
        pairingPort: '36226',
        code: '123456',
        connectionPort: '35499',
      );
      final cleared = start.copyWith(pairingPort: '', code: '');
      expect(cleared.pairingPort, isEmpty);
      expect(cleared.code, isEmpty);
      expect(cleared.host, '192.168.1.20');
    });
  });

  group('pairing screen parsing — MIUI', () {
    test('reads IP, pairing port and code from a MIUI popup', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': 'Pair device with pairing code', 'viewId': 'android:id/title'},
        {'text': 'Wi-Fi pairing code', 'viewId': 'android:id/title'},
        {'text': '123456', 'viewId': 'com.android.settings:id/pairing_code'},
        {'text': 'IP address & Port', 'viewId': 'android:id/title'},
        {'text': '192.168.100.10:36226', 'viewId': null},
      ]);
      final read = PairingScreenReader.readPairingDialog(nodes);

      expect(read.host, '192.168.100.10');
      expect(read.pairingPort, 36226);
      expect(read.code, '123456');
      expect(read.isComplete, isTrue);
      expect(PairingScreenReader.looksLikePairingDialog(nodes), isTrue);
    });

    test('reads a split address/port and a labelled code', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': 'IP address & Port', 'viewId': null},
        {'text': '192.168.100.10', 'viewId': null},
        {'text': 'Wi-Fi pairing code: 445566', 'viewId': null},
      ]);
      final read = PairingScreenReader.readPairingDialog(nodes);

      expect(read.host, '192.168.100.10');
      expect(read.code, '445566');
    });
  });

  group('pairing screen parsing — stock Android', () {
    test('reads the stock pairing dialog', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': 'Wi-Fi pairing code', 'viewId': 'android:id/title'},
        {'text': '654321', 'viewId': null},
        {'text': 'IP address & Port', 'viewId': 'android:id/title'},
        {'text': '192.168.1.42:41765', 'viewId': null},
      ]);
      final read = PairingScreenReader.readPairingDialog(nodes);

      expect(read.host, '192.168.1.42');
      expect(read.pairingPort, 41765);
      expect(read.code, '654321');
    });

    test('an unreadable tree yields nothing rather than a guess', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': 'Settings', 'viewId': null},
        {'text': 'Network & internet', 'viewId': null},
      ]);
      final read = PairingScreenReader.readPairingDialog(nodes);

      expect(read.host, isNull);
      expect(read.pairingPort, isNull);
      expect(read.code, isNull);
      expect(read.isComplete, isFalse);
    });

    test('malformed payloads are ignored instead of throwing', () {
      expect(PairingScreenReader.parseNodes(null), isEmpty);
      expect(PairingScreenReader.parseNodes('nonsense'), isEmpty);
      expect(PairingScreenReader.parseNodes([1, 2, 3]), isEmpty);
      expect(PairingScreenReader.parseNodes([{}]), hasLength(1));
    });
  });

  group('connection port parsing', () {
    test('reads the connection port from the main screen', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': 'Wireless debugging', 'viewId': null},
        {'text': 'IP address & Port', 'viewId': null},
        {'text': '192.168.100.10:35499', 'viewId': null},
      ]);
      expect(PairingScreenReader.readConnectionPort(nodes), 35499);
      expect(PairingScreenReader.looksLikeMainScreen(nodes), isTrue);
    });

    test('refuses to return the pairing port as the connection port', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': '192.168.100.10:36226', 'viewId': null},
      ]);
      expect(
        PairingScreenReader.readConnectionPort(nodes, pairingPort: 36226),
        isNull,
        reason: 'this exact confusion caused the broken-pipe failure',
      );
    });

    test('returns null when the port is outside the valid range', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': '192.168.100.10:99999', 'viewId': null},
      ]);
      expect(PairingScreenReader.readConnectionPort(nodes), isNull);
    });

    test('recovers the host so the user is not asked for it', () {
      final nodes = PairingScreenReader.parseNodes([
        {'text': '192.168.100.10:35499', 'viewId': null},
      ]);
      expect(PairingScreenReader.readHost(nodes), '192.168.100.10');
    });
  });
}
