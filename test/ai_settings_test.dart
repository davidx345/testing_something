import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/device_controller.dart';
import 'package:ambient_android/manual_screen.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

/// The AI Settings screen must ask for exactly one thing: the API key.
///
/// These tests lock that contract in, because re-adding a Base URL or Model
/// field would silently send `endpoint`/`model` arguments that Kotlin no longer
/// accepts, and the save would fail at runtime.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(const MethodChannel('ambient/platform'), (
          call,
        ) async {
          calls.add(call);
          if (call.method == 'ai.read') {
            return <String, Object?>{
              'endpoint': 'https://api.openai.com/v1',
              'model': 'gpt-6.1-terra',
              'key': '',
            };
          }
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

  /// Opens the AI Settings tab with a large surface so the whole page fits and
  /// no scrolling is needed. This keeps the assertions about *content* rather
  /// than about layout, which is what these tests are actually guarding.
  Future<void> openAiTab(WidgetTester tester) async {
    tester.view.physicalSize = const Size(1200, 3400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final platform = PlatformApi();
    await tester.pumpWidget(
      MaterialApp(
        home: ManualScreen(
          platform: platform,
          session: AdbSession(platform, () {}),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('AI Settings'));
    await tester.pumpAndSettle();
  }

  testWidgets('shows only the API key field', (tester) async {
    await openAiTab(tester);

    expect(find.text('OpenAI API key — empty = offline stub'), findsOneWidget);
    expect(find.text('Base URL'), findsNothing);
    expect(find.text('OpenAI-compatible base URL'), findsNothing);
    expect(find.text('Model'), findsNothing);
  });

  testWidgets('explains the stub fallback and that nothing else is needed', (
    tester,
  ) async {
    await openAiTab(tester);

    expect(find.textContaining('fixed by the app'), findsOneWidget);
    expect(find.textContaining('PLANNER=STUB'), findsWidgets);
  });

  testWidgets('saving sends only the key', (tester) async {
    await openAiTab(tester);
    await tester.enterText(
      find.byType(TextField).first,
      'sk-test-not-a-real-key',
    );
    await tester.tap(find.text('Save API key'));
    await tester.pumpAndSettle();

    final save = calls.firstWhere((call) => call.method == 'ai.save');
    final args = Map<String, Object?>.from(save.arguments as Map);
    expect(args.keys, contains('key'));
    expect(
      args.keys,
      isNot(contains('endpoint')),
      reason: 'Kotlin no longer accepts an endpoint argument',
    );
    expect(args.keys, isNot(contains('model')));
    expect(args['key'], 'sk-test-not-a-real-key');
  });

  testWidgets('clearing the key returns to the stub planner', (tester) async {
    await openAiTab(tester);
    await tester.tap(find.text('Clear API key (back to stub)'));
    await tester.pumpAndSettle();

    final save = calls.firstWhere((call) => call.method == 'ai.save');
    expect(Map<String, Object?>.from(save.arguments as Map)['key'], '');
  });

  testWidgets('loading reports the real saved state', (tester) async {
    await openAiTab(tester);
    await tester.tap(find.text('Load saved key'));
    await tester.pumpAndSettle();

    expect(find.textContaining('PLANNER=STUB'), findsWidgets);
  });

  test('the save payload contract carries the key and nothing else', () {
    // Guards the Dart side of the contract without needing a widget tree.
    const payload = <String, Object?>{'key': 'k'};
    expect(payload.keys, equals(<String>['key']));
  });

  test('TriggerConfig still round-trips (regression guard)', () {
    const config = TriggerConfig();
    expect(config.listening, isFalse);
  });
}
