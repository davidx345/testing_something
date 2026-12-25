import 'package:ambient_android/adb_session.dart';
import 'package:ambient_android/manual_pairing_screen.dart';
import 'package:ambient_android/pairing_inputs.dart';
import 'package:ambient_android/platform_api.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

/// Tests for the short manual flow that replaced the screen which caused the
/// field failure: four fields at once, connection port typed into the pairing
/// port, and a stale port reused from the previous attempt.
///
/// `AdbSession` takes a concrete [PlatformApi], so these tests use the real one
/// with mocked channels rather than a fake. That is closer to production anyway.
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
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('ambient/shell'),
          (call) async => null,
        );
  });

  Future<void> pumpScreen(
    WidgetTester tester, {
    String? initialHost,
    VoidCallback? onAdvanced,
  }) async {
    tester.view.physicalSize = const Size(1200, 3600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    final platform = PlatformApi();
    await tester.pumpWidget(
      MaterialApp(
        home: ManualPairingScreen(
          session: AdbSession(platform, () {}),
          initialHost: initialHost,
          onOpenAdvanced: onAdvanced,
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  /// Field labels live in `InputDecoration.labelText`, which `find.text` does
  /// not match. These helpers read the real labels and controllers.
  List<String> fieldLabels(WidgetTester tester) => tester
      .widgetList<TextField>(find.byType(TextField))
      .map((f) => f.decoration?.labelText ?? '')
      .toList();

  List<TextEditingController?> fieldControllers(WidgetTester tester) => tester
      .widgetList<TextField>(find.byType(TextField))
      .map((f) => f.controller)
      .toList();

  int indexOfLabel(WidgetTester tester, String fragment) =>
      fieldLabels(tester).indexWhere((label) => label.contains(fragment));

  Future<void> advanceToFields(WidgetTester tester) async {
    await tester.tap(find.text('I have it open — continue'));
    await tester.pump();
    // `pumpAndSettle` would spin forever once the 1-second countdown timer is
    // running, so use a single frame after starting it.
    await tester.tap(find.text('Popup is open — start the 60s timer'));
    await tester.pump();
  }

  testWidgets('starts at step 1 with no pairing fields visible', (
    tester,
  ) async {
    await pumpScreen(tester);

    expect(find.text('Step 1 of 4'), findsOneWidget);
    expect(find.text('Pair & connect'), findsNothing);
    expect(
      fieldLabels(tester).any((l) => l.contains('Pairing port')),
      isFalse,
      reason: 'no pairing fields before the popup is opened',
    );
  });

  testWidgets('step 2 explains the popup before any typing', (tester) async {
    await pumpScreen(tester);
    await tester.tap(find.text('I have it open — continue'));
    await tester.pumpAndSettle();

    expect(find.text('Step 2 of 4'), findsOneWidget);
    expect(find.textContaining('Pair device with pairing code'), findsWidgets);
  });

  testWidgets('fields appear only after the timer is started', (tester) async {
    await pumpScreen(tester);
    await advanceToFields(tester);

    final labels = fieldLabels(tester);
    expect(labels.any((l) => l.contains('Pairing port')), isTrue);
    expect(labels.any((l) => l.contains('Pairing code')), isTrue);
    expect(labels.any((l) => l.contains('Connection port')), isTrue);
    expect(find.text('Pair & connect'), findsOneWidget);
  });

  testWidgets('the countdown tells the user how long they have', (
    tester,
  ) async {
    await pumpScreen(tester);
    await advanceToFields(tester);

    expect(find.textContaining('Pairing expires in ~'), findsOneWidget);
  });

  testWidgets('a stale host is never prefilled into the port fields', (
    tester,
  ) async {
    await pumpScreen(tester, initialHost: '192.168.100.10');
    await advanceToFields(tester);

    final controllers = fieldControllers(tester);
    // The host may be prefilled: it does not expire.
    expect(
      controllers[indexOfLabel(tester, 'Phone IP')]?.text,
      '192.168.100.10',
    );
    // The single-use values must start empty on every attempt, because a stale
    // port is exactly what broke the previous test run.
    expect(controllers[indexOfLabel(tester, 'Pairing port')]?.text, isEmpty);
    expect(controllers[indexOfLabel(tester, 'Pairing code')]?.text, isEmpty);
    expect(controllers[indexOfLabel(tester, 'Connection port')]?.text, isEmpty);
  });

  testWidgets('reopening the pairing code clears the single-use values', (
    tester,
  ) async {
    await pumpScreen(tester);
    await advanceToFields(tester);

    final portIndex = indexOfLabel(tester, 'Pairing port');
    final codeIndex = indexOfLabel(tester, 'Pairing code');
    final connectionIndex = indexOfLabel(tester, 'Connection port');
    final fields = fieldControllers(tester);
    fields[portIndex]?.text = '36226';
    fields[codeIndex]?.text = '123456';
    fields[connectionIndex]?.text = '35499';
    await tester.pumpAndSettle();

    await tester.tap(find.text('Reopen pairing code (new port + code)'));
    await tester.pump();
    await tester.tap(find.text('Popup is open — start the 60s timer'));
    await tester.pump();

    final after = fieldControllers(tester);
    expect(after[portIndex]?.text, isEmpty, reason: 'pairing port cleared');
    expect(after[codeIndex]?.text, isEmpty, reason: 'code cleared');
    expect(
      after[connectionIndex]?.text,
      isEmpty,
      reason: 'connection port cleared',
    );
  });

  testWidgets('identical ports are refused before any network call', (
    tester,
  ) async {
    await pumpScreen(tester);
    await advanceToFields(tester);

    final fields = fieldControllers(tester);
    fields[indexOfLabel(tester, 'Phone IP')]?.text = '192.168.100.10';
    fields[indexOfLabel(tester, 'Pairing port')]?.text = '35499';
    fields[indexOfLabel(tester, 'Pairing code')]?.text = '123456';
    fields[indexOfLabel(tester, 'Connection port')]?.text = '35499';
    await tester.pumpAndSettle();

    await tester.tap(find.text('Pair & connect'));
    await tester.pump();

    expect(
      find.textContaining('cannot be the same'),
      findsOneWidget,
      reason: 'this is the exact mistake that produced the broken-pipe error',
    );
  });

  testWidgets('the advanced screen stays reachable', (tester) async {
    var opened = false;
    await pumpScreen(tester, onAdvanced: () => opened = true);

    await tester.tap(find.text('Advanced (Probe, Agent, AI settings)'));
    await tester.pumpAndSettle();

    expect(opened, isTrue);
  });

  group('session-level guard', () {
    test('pairAndConnect refuses identical ports', () async {
      final platform = PlatformApi();
      final session = AdbSession(platform, () {});
      await expectLater(
        session.pairAndConnect('192.168.100.10', 35499, '123456', 35499),
        throwsA(
          isA<ArgumentError>().having(
            (e) => e.message.toString(),
            'message',
            contains('cannot be the same'),
          ),
        ),
      );
    });

    test('validation rejects the stale-port scenario end to end', () {
      // What the tester actually submitted.
      final result = PairingInputs.validate(
        const PairingFields(
          host: '192.168.100.10',
          pairingPort: '35499',
          code: '123456',
          connectionPort: '35499',
        ),
      );
      expect(result.ok, isFalse);
      expect(result.hint, contains('main Wireless debugging screen'));
    });
  });
}
