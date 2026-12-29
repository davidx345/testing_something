import 'platform_api.dart';

class PaymentApi {
  PaymentApi(this.platform);
  final PlatformApi platform;
  Future<Map<dynamic, dynamic>> prepare(String task) async {
    if (task.trim().isEmpty || task.length > 2000) {
      throw ArgumentError(
        'Describe the transfer amount, bank, account and recipient name',
      );
    }
    final request = await platform.call<Map<dynamic, dynamic>>(
      'payment.prepare',
      {'task': task},
    );
    if (request == null || request['id'] is! String) {
      throw const FormatException('Transfer review unavailable');
    }
    return request;
  }

  Future<String> authorize(String id) async {
    final approved = await platform.call<Map<dynamic, dynamic>>(
      'payment.authorize',
      {'id': id},
    );
    final token = approved?['token'];
    if (token is! String || token.isEmpty) {
      throw StateError('Android did not authorize the transfer');
    }
    return token;
  }

  Future<void> run(String token) =>
      platform.call<void>('payment.run', {'token': token});
}
