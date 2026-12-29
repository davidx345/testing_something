import 'package:ambient_android/planner_key_prompt.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

class KeyPlatform extends PlatformApi {
  bool configured = false;
  int saves = 0;
  @override
  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) async {
    if (method == 'ai.status') return {'configured': configured} as T;
    if (method == 'ai.save') {
      saves++;
      configured = true;
      return null;
    }
    throw StateError('Unexpected method');
  }
}

void main() {
  testWidgets('missing key prompts once and sends it only to native storage', (
    tester,
  ) async {
    final platform = KeyPlatform();
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            body: TextButton(
              onPressed: () => ensurePlannerKey(context, platform),
              child: const Text('Start task'),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('Start task'));
    await tester.pumpAndSettle();
    expect(find.text('Set your OpenAI key for testing'), findsOneWidget);
    expect(tester.widget<TextField>(find.byType(TextField)).obscureText, true);
    await tester.enterText(find.byType(TextField), 'fake-test-key');
    await tester.tap(find.text('Save encrypted key'));
    await tester.pumpAndSettle();
    expect(platform.saves, 1);
    await tester.tap(find.text('Start task'));
    await tester.pumpAndSettle();
    expect(find.text('Set your OpenAI key for testing'), findsNothing);
  });
  testWidgets('cancel does not save a key or claim readiness', (tester) async {
    final platform = KeyPlatform();
    bool? ready;
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            body: TextButton(
              onPressed: () async {
                ready = await ensurePlannerKey(context, platform);
              },
              child: const Text('Start task'),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('Start task'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    expect(platform.saves, 0);
    expect(ready, false);
  });
}
