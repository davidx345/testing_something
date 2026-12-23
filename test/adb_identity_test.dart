import 'package:ambient_android/adb_identity.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter_test/flutter_test.dart';

class MemoryPlatform extends PlatformApi {
  String? value;
  int writes = 0;
  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    if (method == 'identity.read') return value as T?;
    if (method == 'identity.write') {
      writes++;
      value = arguments!['value'] as String;
      return null;
    }
    throw StateError('Unexpected method: $method');
  }
}

void main() {
  test(
    'reuses the same RSA identity after a new controller is created',
    () async {
      final platform = MemoryPlatform();
      final first = await AdbIdentity(platform).load();
      final restored = await AdbIdentity(platform).load();
      expect(
        restored.exportKeyPairForStorage(),
        first.exportKeyPairForStorage(),
      );
      expect(platform.writes, 1);
    },
  );
  test(
    'corrupt persisted identity fails instead of silently replacing trust',
    () async {
      final platform = MemoryPlatform()
        ..value = '{"adbKeyName":"ambient@android","keyPair":{}}';
      await expectLater(AdbIdentity(platform).load(), throwsArgumentError);
      expect(platform.writes, 0);
    },
  );
}
