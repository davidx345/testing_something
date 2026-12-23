import 'dart:convert';
import 'dart:isolate';

import 'package:flutter_adb/flutter_adb.dart';

import 'platform_api.dart';

class AdbIdentity {
  AdbIdentity(this.platform);
  final PlatformApi platform;
  Future<AdbCrypto>? _identity;

  Future<AdbCrypto> load() => _identity ??= _load();
  Future<AdbCrypto> _load() async {
    final stored = await platform.call<String>('identity.read');
    if (stored != null) {
      final value = jsonDecode(stored) as Map<String, dynamic>;
      return AdbCrypto(
        adbKeyName: value['adbKeyName'] as String,
        keyPair: AdbCrypto.keyPairFromStorageMap(
          Map<String, dynamic>.from(value['keyPair'] as Map),
        ),
      );
    }
    final key = await Isolate.run(
      () => AdbCrypto(adbKeyName: 'ambient@android').exportKeyPairForStorage(),
    );
    await platform.call<void>('identity.write', {
      'value': jsonEncode({'adbKeyName': 'ambient@android', 'keyPair': key}),
    });
    return AdbCrypto(
      keyPair: AdbCrypto.keyPairFromStorageMap(key),
      adbKeyName: 'ambient@android',
    );
  }
}
