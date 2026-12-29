import 'package:ambient_android/payment_api.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter_test/flutter_test.dart';

class PaymentPlatform extends PlatformApi {
  final calls = <String>[];
  final arguments = <Map<String, Object?>?>[];
  bool approved = false;
  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? args]) async {
    calls.add(method);
    arguments.add(args);
    if (method == 'payment.prepare') return {'id': 'review'} as T;
    if (method == 'payment.authorize') {
      return (approved ? {'token': 'one-use'} : <String, String>{}) as T;
    }
    return null;
  }
}

void main() {
  test('missing Android approval never starts bank execution', () async {
    final platform = PaymentPlatform();
    await expectLater(
      PaymentApi(platform).authorize('review'),
      throwsStateError,
    );
    expect(platform.calls, ['payment.authorize']);
  });
  test('execution sends only the native grant, never credentials', () async {
    final platform = PaymentPlatform()..approved = true;
    final api = PaymentApi(platform);
    final token = await api.authorize('review');
    await api.run(token);
    expect(platform.arguments.last, {'token': 'one-use'});
    expect(platform.calls, ['payment.authorize', 'payment.run']);
  });
  test('empty transfer request cannot reach the parser', () async {
    final platform = PaymentPlatform();
    await expectLater(PaymentApi(platform).prepare(''), throwsArgumentError);
    expect(platform.calls, isEmpty);
  });
}
