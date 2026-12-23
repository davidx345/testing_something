import 'dart:async';

import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:ambient_android/shell_bridge.dart';
import 'package:flutter_test/flutter_test.dart';

class DelayedPlatform extends PlatformApi {
  final stopped = Completer<void>();
  int transitions = 0;

  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    expect(method, 'shell.state');
    expect(arguments?['connected'], false);
    transitions++;
    await stopped.future;
    return null;
  }
}

class BrokenShell implements ShellBridge {
  @override
  Future<void> close() async => throw StateError('Shell close failed');

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  tearDown(() => PlatformApi.shell.setMethodCallHandler(null));

  test('native shutdown is notified even when shell close fails', () async {
    final platform = DelayedPlatform()..stopped.complete();
    final session = AdbSession(platform, () {})..bridge = BrokenShell();
    await expectLater(session.disconnect(), throwsStateError);
    expect(platform.transitions, 1);
    expect(session.bridge, isNull);
  });

  test(
    'concurrent disconnect callers wait for the same native shutdown',
    () async {
      final platform = DelayedPlatform();
      final session = AdbSession(platform, () {});
      final first = session.disconnect();
      final second = session.disconnect();
      expect(identical(first, second), true);
      await Future<void>.delayed(Duration.zero);
      expect(platform.transitions, 1);
      platform.stopped.complete();
      await Future.wait([first, second]);
      await session.disconnect();
      expect(platform.transitions, 2);
    },
  );
}
