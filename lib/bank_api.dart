import 'platform_api.dart';

class InstalledBankApp {
  const InstalledBankApp(this.packageName, this.name);
  final String packageName;
  final String name;
  factory InstalledBankApp.fromMap(Map<dynamic, dynamic> value) {
    final package = value['package'];
    final name = value['name'];
    if (package is! String ||
        package.isEmpty ||
        name is! String ||
        name.isEmpty) {
      throw const FormatException('Invalid installed app record');
    }
    return InstalledBankApp(package, name);
  }
}

class BankApi {
  BankApi(this.platform);
  final PlatformApi platform;
  Future<List<InstalledBankApp>> installed() async {
    final values = await platform.call<List<dynamic>>('bank.apps');
    if (values == null) {
      throw const FormatException('Installed app list unavailable');
    }
    return values.map((value) {
      if (value is! Map) {
        throw const FormatException('Invalid installed app record');
      }
      return InstalledBankApp.fromMap(value);
    }).toList();
  }

  Future<Map<dynamic, dynamic>> select(String package) =>
      _map('bank.select', {'package': package});
  Future<Map<dynamic, dynamic>> save(
    String package,
    String login,
    String password, {
    required bool consent,
    bool smsConsent = false,
    String transactionPin = '',
  }) {
    if (!consent) {
      throw StateError('Consent to local login storage is required');
    }
    if (login.trim().isEmpty ||
        login.length > 128 ||
        password.isEmpty ||
        password.length > 256) {
      throw ArgumentError('Enter a valid login ID and password or PIN');
    }
    if (transactionPin.isNotEmpty &&
        !RegExp(r'^[0-9]{4,8}$').hasMatch(transactionPin)) {
      throw ArgumentError('Enter a 4–8 digit transaction PIN');
    }
    return _map('bank.save', {
      'package': package,
      'login': login.trim(),
      'password': password,
      'consent': true,
      'smsConsent': smsConsent,
      'transactionPin': transactionPin,
    });
  }

  Future<Map<dynamic, dynamic>> start() => _map('bank.start');
  Future<Map<dynamic, dynamic>> inspect() => _map('bank.inspect');
  Future<Map<dynamic, dynamic>> fill(String token, {required bool confirmed}) {
    if (!confirmed || token.isEmpty) {
      throw StateError('Inspect the bank screen and confirm autofill first');
    }
    return _map('bank.fillLogin', {'token': token, 'confirmed': true});
  }

  Future<void> stop() => platform.call<void>('bank.stop');
  Future<Map<dynamic, dynamic>> submitOtp(String token, String code) {
    if (token.isEmpty || !RegExp(r'^[0-9]{4,8}$').hasMatch(code)) {
      throw ArgumentError('Enter the 4–8 digit OTP for this bank challenge');
    }
    return _map('otp.submit', {
      'token': token,
      'code': code,
      'confirmed': true,
    });
  }

  Future<void> delete(String package) =>
      platform.call<void>('bank.delete', {'package': package});
  Future<Map<dynamic, dynamic>> _map(
    String method, [
    Map<String, Object?>? args,
  ]) async {
    final value = await platform.call<Map<dynamic, dynamic>>(method, args);
    if (value == null) throw FormatException('$method returned no result');
    return value;
  }
}
