import 'package:ambient_android/autopair_contract.dart';
import 'package:flutter_test/flutter_test.dart';

/// The Kotlin side (task-1 `PairingScreenParser.kt`) owns the canonical
/// accessibility-node parsing. Dart does not duplicate it. What Dart *must* do
/// is refuse to act on a malformed payload, so these tests exercise the
/// defensive normalizer/validator on the event-stream boundary.
void main() {
  group('credentials payloads from the ambient/autopair event stream', () {
    test('accepts a well-formed IPv4 + pairing port + six-digit code', () {
      final credentials = parseCredentials({
        'type': 'credentials',
        'host': '192.168.1.42',
        'pairingPort': 41765,
        'code': '123456',
      });
      expect(credentials.host, '192.168.1.42');
      expect(credentials.pairingPort, 41765);
      expect(credentials.code, '123456');
    });

    test('accepts a 6-digit code with leading zeros', () {
      final credentials = parseCredentials({
        'host': '10.0.0.7',
        'pairingPort': 37000,
        'code': '000042',
      });
      expect(credentials.code, '000042');
      expect(isValidPairingCode(credentials.code), isTrue);
    });

    test('accepts an integral numeric port as Android may send a Long', () {
      final credentials = parseCredentials({
        'host': '10.0.0.7',
        'pairingPort': 41765.0,
        'code': '654321',
      });
      expect(credentials.pairingPort, 41765);
    });

    test('rejects a short, long, or non-numeric code', () {
      for (final code in <Object?>[
        '12345',
        '1234567',
        '12345a',
        '',
        null,
        123456,
      ]) {
        expect(
          () => parseCredentials({
            'host': '192.168.1.42',
            'pairingPort': 41765,
            'code': code,
          }),
          throwsA(isA<AutopairContractError>()),
          reason: 'code $code must be rejected',
        );
      }
    });

    test('rejects a code with separating spaces instead of guessing', () {
      expect(
        () => parseCredentials({
          'host': '192.168.1.42',
          'pairingPort': 41765,
          'code': '123 456',
        }),
        throwsA(isA<AutopairContractError>()),
      );
    });

    test('rejects a malformed host', () {
      for (final host in <Object?>[
        '192.168.1',
        '192.168.1.256',
        '999.1.1.1',
        '192.168.01.1',
        'phone.local',
        '',
        null,
        42,
      ]) {
        expect(
          () => parseCredentials({
            'host': host,
            'pairingPort': 41765,
            'code': '123456',
          }),
          throwsA(isA<AutopairContractError>()),
          reason: 'host $host must be rejected',
        );
      }
    });

    test('rejects an out-of-range or missing port', () {
      for (final port in <Object?>[0, -1, 65536, '41765', null]) {
        expect(
          () => parseCredentials({
            'host': '192.168.1.42',
            'pairingPort': port,
            'code': '123456',
          }),
          throwsA(isA<AutopairContractError>()),
          reason: 'port $port must be rejected',
        );
      }
    });
  });

  group('connectionPort payloads', () {
    test('accepts a well-formed endpoint', () {
      final endpoint = parseConnectionPort({
        'type': 'connectionPort',
        'host': '192.168.1.42',
        'port': 37891,
      });
      expect(endpoint.host, '192.168.1.42');
      expect(endpoint.port, 37891);
      expect(endpoint.label, '192.168.1.42:37891');
    });

    test('rejects a malformed payload rather than reusing a pairing port', () {
      expect(
        () => parseConnectionPort({'host': '192.168.1.42', 'port': 0}),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => parseConnectionPort({'port': 37891}),
        throwsA(isA<AutopairContractError>()),
      );
    });
  });

  group('event decoding', () {
    test('decodes every documented step name', () {
      const wire = {
        'ENABLING_DEV_OPTIONS': AutopairStep.enablingDevOptions,
        'WIRELESS_DEBUGGING': AutopairStep.wirelessDebugging,
        'READING_CODE': AutopairStep.readingCode,
        'WAITING_FOR_DART': AutopairStep.waitingForDart,
        'CONNECTION_PORT': AutopairStep.connectionPort,
        'DONE': AutopairStep.done,
      };
      for (final entry in wire.entries) {
        final event = AutopairEvent.decode({'type': 'step', 'step': entry.key});
        expect(event, isA<AutopairStepEvent>());
        expect((event as AutopairStepEvent).step, entry.value);
      }
    });

    test('every step has a non-empty user label', () {
      for (final step in AutopairStep.values) {
        expect(step.label.trim(), isNotEmpty);
        expect(step.wireName, step.wireName.toUpperCase());
      }
    });

    test('decodes requiresUserAction with the exact instruction', () {
      final event = AutopairEvent.decode({
        'type': 'requiresUserAction',
        'instruction': "Tap 'Build number' 7 times on the About phone screen",
      });
      expect(event, isA<AutopairRequiresUserActionEvent>());
      expect(
        (event as AutopairRequiresUserActionEvent).instruction,
        "Tap 'Build number' 7 times on the About phone screen",
      );
    });

    test('decodes an error event with a treeDump', () {
      final event = AutopairEvent.decode({
        'type': 'error',
        'error': 'resource-id pairing_code not found',
        'treeDump': 'node text="******"',
      });
      expect(event, isA<AutopairErrorEvent>());
      final error = event as AutopairErrorEvent;
      expect(error.error, 'resource-id pairing_code not found');
      expect(error.treeDump, 'node text="******"');
    });

    test('an error event without a dump keeps treeDump null', () {
      final error = AutopairEvent.decode({
        'type': 'error',
        'error': 'aborted',
      }) as AutopairErrorEvent;
      expect(error.treeDump, isNull);
    });

    test('rejects unknown types, unknown steps, and missing text', () {
      expect(
        () => AutopairEvent.decode({'type': 'surprise'}),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => AutopairEvent.decode({'type': 'step', 'step': 'MADE_UP'}),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => AutopairEvent.decode({'type': 'requiresUserAction'}),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => AutopairEvent.decode({'type': 'error', 'error': '   '}),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => AutopairEvent.decode('nope'),
        throwsA(isA<AutopairContractError>()),
      );
      expect(
        () => AutopairEvent.decode(null),
        throwsA(isA<AutopairContractError>()),
      );
    });
  });

  group('pairing code redaction', () {
    test('redactCode masks the code and never echoes it', () {
      expect(redactCode('123456'), redactedCode);
      expect(redactCode('123456'), isNot(contains('123456')));
      expect(redactCode(null), '');
      expect(redactCode(''), '');
    });

    test('credentials toString never contains the code', () {
      const credentials = PairingCredentials(
        host: '192.168.1.42',
        pairingPort: 41765,
        code: '987654',
      );
      expect(credentials.toString(), isNot(contains('987654')));
      expect(credentials.debugLabel, isNot(contains('987654')));
      expect(credentials.toString(), contains(redactedCode));
      expect(credentials.debugLabel, contains('192.168.1.42:41765'));
    });

    test('scrubSecrets masks standalone six-digit runs in free text', () {
      expect(
        scrubSecrets('Pairing failed for code 123456 on port 41765'),
        'Pairing failed for code ****** on port 41765',
      );
      // Ports and longer numbers are not six digits and stay readable.
      expect(scrubSecrets('port 41765'), 'port 41765');
      expect(scrubSecrets('id 1234567'), 'id 1234567');
      expect(scrubSecrets('id 12345'), 'id 12345');
    });

    test('scrubSecrets masks several codes in one dump', () {
      expect(scrubSecrets('a=112233 b=445566'), 'a=****** b=******');
    });
  });

  group('manual entry validation', () {
    test('requires a real host, a real port and a six-digit code', () {
      expect(
        validateManualEntry(
          host: '',
          pairingPort: 41765,
          code: '123456',
          needsCode: true,
        ),
        isNotNull,
      );
      expect(
        validateManualEntry(
          host: '192.168.1.42',
          pairingPort: 0,
          code: '123456',
          needsCode: true,
        ),
        isNotNull,
      );
      expect(
        validateManualEntry(
          host: '192.168.1.42',
          pairingPort: 41765,
          code: '12345',
          needsCode: true,
        ),
        isNotNull,
      );
      expect(
        validateManualEntry(
          host: '192.168.1.42',
          pairingPort: 41765,
          code: '123456',
          needsCode: true,
        ),
        isNull,
      );
    });

    test('the connect-only path does not demand a code', () {
      expect(
        validateManualEntry(
          host: '192.168.1.42',
          pairingPort: 37891,
          code: '',
          needsCode: false,
        ),
        isNull,
      );
    });
  });
}
