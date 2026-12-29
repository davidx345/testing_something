import 'package:ambient_android/main.dart';
import 'package:ambient_android/bank_setup_screen.dart';
import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

/// Stage 3 pairing rework: the entry screen offers automatic setup first and a
/// SHORT manual fallback second. These tests walk that real journey and assert
/// nothing is touched before consent.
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
          if (call.method == 'bank.apps') {
            return [
              {
                'package': 'org.example.communitybank',
                'name': 'Community Bank',
              },
            ];
          }
          if (call.method == 'bank.select') return {'saved': false};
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
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/autopair'),
          (call) async => null,
        );
  });

  testWidgets('shows the consent disclosure before anything else', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();

    expect(find.textContaining('Wireless debugging'), findsWidgets);
    await tester.scrollUntilVisible(
      find.text('I consent & set up phone'),
      150,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    // The primary action is the automatic one.
    expect(find.text('I consent & set up phone'), findsOneWidget);
    await tester.scrollUntilVisible(
      find.text('Manual setup (3 numbers)'),
      150,
      scrollable: find.byType(Scrollable).first,
    );
    // The fallback is described by how little it asks for.
    expect(find.text('Manual setup (3 numbers)'), findsOneWidget);
    // Nothing may be touched before consent.
    expect(methodCalls, isEmpty);
  });

  testWidgets('bank discovery after verified setup keeps saving opt in', (
    tester,
  ) async {
    final platform = PlatformApi();
    final session = AdbSession(platform, () {})
      ..connected = true; // Verified-session test fixture.
    await tester.pumpWidget(
      MaterialApp(
        home: BankSetupScreen(
          platform: platform,
          session: session,
          onManualSetup: (_) {},
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(methodCalls, contains('bank.apps'));
    await tester.tap(find.text('Community Bank'));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('Save encrypted bank details'),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    final save = tester.widget<OutlinedButton>(
      find.widgetWithText(OutlinedButton, 'Save encrypted bank details'),
    );
    expect(save.onPressed, isNull);
    expect(methodCalls, isNot(contains('bank.save')));
    final secret = tester
        .widgetList<TextField>(find.byType(TextField))
        .firstWhere(
          (field) => field.decoration?.labelText == 'Login password / PIN',
        );
    expect(secret.obscureText, true);
  });

  testWidgets('the manual fallback is the SHORT flow, not the old screen', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(
      find.text('Manual setup (3 numbers)'),
      150,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('Manual setup (3 numbers)'));
    await tester.pumpAndSettle();

    // One action at a time.
    expect(find.text('Step 1 of 4'), findsOneWidget);
    expect(find.text('Open Wireless debugging'), findsOneWidget);
    // The old four-field screen is NOT what the user meets first.
    expect(find.text('Pair & connect on this phone'), findsNothing);
  });

  testWidgets('the short flow never shows fields before the popup step', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('Manual setup (3 numbers)'),
      150,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('Manual setup (3 numbers)'));
    await tester.pumpAndSettle();

    final labels = tester
        .widgetList<TextField>(find.byType(TextField))
        .map((f) => f.decoration?.labelText ?? '')
        .toList();
    expect(labels.any((l) => l.contains('Pairing port')), isFalse);
    expect(labels.any((l) => l.contains('Six-digit')), isFalse);
  });
  testWidgets('denied setup cannot open bank credential discovery', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('I consent & set up phone'),
      150,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.text('I consent & set up phone'));
    await tester.pumpAndSettle();
    expect(methodCalls, contains('permissions'));
    expect(methodCalls, isNot(contains('bank.apps')));
    expect(methodCalls, isNot(contains('bank.save')));
  });
}
