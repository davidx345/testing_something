import 'package:ambient_android/bank_api.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter_test/flutter_test.dart';

class BankPlatform extends PlatformApi {
  final methods = <String>[];
  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    methods.add(method);
    if (method == 'bank.apps') {
      return <dynamic>[
        {'package': 'org.example.communitybank', 'name': 'Community Bank'},
      ] as T;
    }
    return <dynamic, dynamic>{'saved': true, 'loginHint': '••••5678'} as T;
  }
}

void main() {
  test('OTP provision never writes a login profile', () async {
    final platform = BankPlatform();
    await BankApi(platform).submitOtp('challenge-token', '001234');
    expect(platform.methods, ['otp.submit']);
  });
  test('OTP provision rejects missing challenge or malformed code', () {
    final platform = BankPlatform();
    expect(
      () => BankApi(platform).submitOtp('', '123456'),
      throwsArgumentError,
    );
    expect(
      () => BankApi(platform).submitOtp('token', 'bad'),
      throwsArgumentError,
    );
    expect(platform.methods, isEmpty);
  });
  test('installed banks are not limited to named wallet packages', () async {
    final apps = await BankApi(BankPlatform()).installed();
    expect(apps.single.packageName, 'org.example.communitybank');
  });
  test('no credential storage occurs without consent', () async {
    final platform = BankPlatform();
    expect(
      () => BankApi(platform)
          .save('org.example.bank', 'test-user', 'test-only', consent: false),
      throwsStateError,
    );
    expect(platform.methods, isEmpty);
  });
  test('empty login does not cross the native boundary', () async {
    final platform = BankPlatform();
    expect(
      () =>
          BankApi(platform)
              .save('org.example.bank', '', 'test-only', consent: true),
      throwsArgumentError,
    );
    expect(platform.methods, isEmpty);
  });
  test(
    'storage exposes masked metadata rather than reading secrets back',
    () async {
      final platform = BankPlatform();
      final result = await BankApi(platform)
          .save('org.example.bank', 'test-user', 'test-only', consent: true);
      expect(result.containsKey('password'), false);
      expect(platform.methods, ['bank.save']);
    },
  );
  test('autofill cannot be requested without a confirmed inspected screen', () {
    final platform = BankPlatform();
    expect(() => BankApi(platform).fill('', confirmed: true), throwsStateError);
    expect(
      () => BankApi(platform).fill('screen-token', confirmed: false),
      throwsStateError,
    );
    expect(platform.methods, isEmpty);
  });
}
