import 'package:ambient_android/shell_bridge.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('waits for a real exit marker, not an echoed printf command', () async {
    final capture = CommandCapture('__AMBIENT_EXIT_test__');
    capture.add("echo ok; printf '__AMBIENT_EXIT_test__%d'\n");
    expect(capture.result.isCompleted, isFalse);
    capture.add('ok\r\n__AMBIENT_EXIT_test__0\r\n');
    final result = await capture.result.future;
    expect(result.exitCode, 0);
    expect(result.output, contains('ok'));
  });
  test(
    'handles marker split across payloads and preserves failure exit code',
    () async {
      final capture = CommandCapture('__AMBIENT_EXIT_a__');
      capture.add('permission denied\n__AMBIENT_');
      capture.add('EXIT_a__7\n');
      final result = await capture.result.future;
      expect(result.exitCode, 7);
      expect(result.output, 'permission denied');
    },
  );
  test('closed channel fails a pending command', () async {
    final capture = CommandCapture('__AMBIENT_EXIT_a__');
    final failed = expectLater(capture.result.future, throwsStateError);
    capture.fail(StateError('closed'));
    await failed;
  });
  test(
    'bounds output instead of waiting forever for oversized replies',
    () async {
      final capture = CommandCapture('__AMBIENT_EXIT_a__');
      final failed = expectLater(capture.result.future, throwsStateError);
      capture.add(String.fromCharCodes(List.filled(1048577, 120)));
      await failed;
    },
  );
}
