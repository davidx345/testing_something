import 'package:ambient_android/main.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';

/// Stage 2 makes [ConsentScreen] the entry point, so these tests walk the real
/// user journey: consent first, then the preserved Stage 1 UI behind the
/// advanced link. They also assert the decline path touches nothing.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final methodCalls = <String>[];

  setUp(() {
    methodCalls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(const MethodChannel('ambient/platform'), (
          call,
        ) async {
          methodCalls.add(call.method);
          return null;
        });
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/events'),
          (call) async => null,
        );
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/shell'),
          (call) async => null,
        );
  });

  testWidgets('shows the consent disclosure before anything else', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();

    expect(find.textContaining('Wireless debugging'), findsWidgets);
    expect(find.text('I consent & set up Ambient'), findsOneWidget);
    expect(find.text('Manual setup (advanced)'), findsOneWidget);
    // Nothing may be touched before consent.
    expect(methodCalls, isEmpty);
  });

  testWidgets('manual setup keeps the Stage 1 UI reachable', (tester) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();

    await tester.tap(find.text('Manual setup (advanced)'));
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
    // The Stage 1 promise still holds: no external adb instructions.
    expect(find.textContaining('run adb pair'), findsNothing);
  });

  testWidgets('manual pairing validates before opening the shell', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Manual setup (advanced)'));
    await tester.pumpAndSettle();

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
