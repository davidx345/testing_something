import 'package:ambient_android/platform_api.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test(
    'multiple screens share events and cancelling one preserves the other',
    () async {
      var listens = 0;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(const MethodChannel('ambient/events'), (
            call,
          ) async {
            if (call.method == 'listen') listens++;
            return null;
          });
      final first = <dynamic>[];
      final second = <dynamic>[];
      final a = PlatformApi.eventStream.listen(first.add);
      final b = PlatformApi.eventStream.listen(second.add);
      await Future<void>.delayed(Duration.zero);
      ServicesBinding.instance.channelBuffers.push(
        'ambient/events',
        const StandardMethodCodec().encodeSuccessEnvelope({'type': 'handoff'}),
        (_) {},
      );
      await Future<void>.delayed(Duration.zero);
      expect(listens, 1);
      expect(first, hasLength(1));
      expect(second, hasLength(1));
      await b.cancel();
      ServicesBinding.instance.channelBuffers.push(
        'ambient/events',
        const StandardMethodCodec().encodeSuccessEnvelope({
          'type': 'log',
          'line': 'SERVICE_STOPPED',
        }),
        (_) {},
      );
      await Future<void>.delayed(Duration.zero);
      expect(first, hasLength(2));
      expect(second, hasLength(1));
      await a.cancel();
    },
  );
}
