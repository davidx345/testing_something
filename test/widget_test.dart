import 'package:ambient_android/main.dart';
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
    // The primary action is the automatic one.
    expect(find.text('Set up pairing automatically'), findsOneWidget);
    // The fallback is described by how little it asks for.
    expect(find.text('Manual setup (3 numbers)'), findsOneWidget);
    // Nothing may be touched before consent.
    expect(methodCalls, isEmpty);
  });

  testWidgets('the manual fallback is the SHORT flow, not the old screen', (
    tester,
  ) async {
    await tester.pumpWidget(const AmbientApp());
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
    await tester.tap(find.text('Manual setup (3 numbers)'));
    await tester.pumpAndSettle();

    final labels = tester
        .widgetList<TextField>(find.byType(TextField))
        .map((f) => f.decoration?.labelText ?? '')
        .toList();
    expect(labels.any((l) => l.contains('Pairing port')), isFalse);
    expect(labels.any((l) => l.contains('Six-digit')), isFalse);
  });
}
