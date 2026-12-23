import 'package:ambient_android/main.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUp(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/platform'),
          (call) async => null,
        );
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/events'),
          (call) async => null,
        );
  });
  testWidgets('starts disconnected and validates before pairing', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();
    expect(find.text('SHELL_CONNECTED=false'), findsOneWidget);
    await tester.scrollUntilVisible(
      find.text('Pair & connect on this phone'),
      180,
      scrollable: find
          .descendant(
            of: find.byType(ListView).first,
            matching: find.byType(Scrollable),
          )
          .first,
    );
    expect(find.text('Pair & connect on this phone'), findsOneWidget);
    expect(find.textContaining('run adb pair'), findsNothing);
    await tester.tap(find.text('Pair & connect on this phone'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('I consent'));
    await tester.pumpAndSettle();
    expect(
      find.textContaining('Enter the phone IP address', findRichText: true),
      findsOneWidget,
    );
    expect(find.text('SHELL_CONNECTED=true'), findsNothing);
  });
}
