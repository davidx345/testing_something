import 'dart:async';

import 'adb_session.dart';
import 'autopair_contract.dart';
import 'device_controller.dart';

/// Prompts the user for POST_NOTIFICATIONS. Injected so tests never touch a
/// real permission dialog.
typedef NotificationPrompt = Future<bool> Function();

/// The exact user-visible stage of the auto-pair flow. Order matters: the UI
/// renders the list in this order and marks everything up to [current] done.
enum AutopairStage {
  notifications('Notifications'),
  accessibility('Accessibility'),
  devOptions('Enabling dev options'),
  wirelessDebugging('Wireless debugging'),
  readingCode('Reading code'),
  pairing('Pairing'),
  connecting('Connecting'),
  fixedTcp('Preparing mobile-data connection'),
  ready('Ready');

  const AutopairStage(this.label);
  final String label;
}

/// A recorded side effect. Used by tests (and by the consent screen) to assert
/// that a declined path performed nothing at all.
class FlowCall {
  const FlowCall(this.method, [this.arguments]);
  final String method;
  final Map<String, Object?>? arguments;

  @override
  String toString() => 'FlowCall($method, $arguments)';
}

/// What the UI should render right now.
class AutopairState {
  const AutopairState({
    this.stage = AutopairStage.notifications,
    this.completed = const <AutopairStage>{},
    this.busy = false,
    this.error,
    this.instruction,
    this.treeDump,
    this.detectedHost,
    this.detectedPairingPort,
    this.detectedConnectionPort,
  });

  final AutopairStage stage;

  /// Stages proven finished. Nothing is added without evidence.
  final Set<AutopairStage> completed;

  final bool busy;
  final String? error;

  /// Set when the platform reported `requiresUserAction`. Shown verbatim.
  final String? instruction;

  /// Code-redacted native node-tree dump attached to a failure.
  final String? treeDump;

  /// Values detected before a failure, used to prefill Manual Setup. Never
  /// contains the pairing code.
  final String? detectedHost;
  final int? detectedPairingPort;
  final int? detectedConnectionPort;

  bool get isReady => completed.contains(AutopairStage.ready);
  bool get isFailed => error != null;
  bool get needsUserAction => instruction != null;

  /// A short, secret-free line for logs and for the manual-setup handoff.
  String get detectedLabel {
    final host = detectedHost ?? 'unknown host';
    final pair = detectedPairingPort?.toString() ?? 'unknown';
    final connect = detectedConnectionPort?.toString() ?? 'unknown';
    return 'host=$host pairingPort=$pair connectionPort=$connect';
  }

  AutopairState copyWith({
    AutopairStage? stage,
    Set<AutopairStage>? completed,
    bool? busy,
    String? error,
    String? instruction,
    String? treeDump,
    String? detectedHost,
    int? detectedPairingPort,
    int? detectedConnectionPort,
    bool clearError = false,
    bool clearInstruction = false,
  }) => AutopairState(
    stage: stage ?? this.stage,
    completed: completed ?? this.completed,
    busy: busy ?? this.busy,
    error: clearError ? null : (error ?? this.error),
    instruction: clearInstruction ? null : (instruction ?? this.instruction),
    treeDump: clearError ? null : (treeDump ?? this.treeDump),
    detectedHost: detectedHost ?? this.detectedHost,
    detectedPairingPort: detectedPairingPort ?? this.detectedPairingPort,
    detectedConnectionPort:
        detectedConnectionPort ?? this.detectedConnectionPort,
  );
}

/// Outcome of one auto-pair attempt.
sealed class AutopairResult {
  const AutopairResult();
}

class AutopairSuccess extends AutopairResult {
  const AutopairSuccess(this.host, this.connectionPort);
  final String host;
  final int connectionPort;
}

/// Any failure. [manualHost]/[manualPairingPort]/[manualConnectionPort] prefill
/// Manual Setup with whatever was legitimately detected — and never a code.
class AutopairFailure extends AutopairResult {
  const AutopairFailure(
    this.message, {
    this.treeDump,
    this.manualHost,
    this.manualPairingPort,
    this.manualConnectionPort,
  });

  final String message;
  final String? treeDump;
  final String? manualHost;
  final int? manualPairingPort;
  final int? manualConnectionPort;
}

/// Non-failure halt: the platform needs a physical tap from the user before it
/// can continue. The flow stops and reports the exact instruction.
class AutopairNeedsUser extends AutopairResult {
  const AutopairNeedsUser(this.instruction);
  final String instruction;
}

/// Drives the whole Stage 2 setup: notifications, accessibility, the native
/// auto-pair coordinator, real ADB pairing, real ADB connection, and the shell
/// verification that finally sets `SHELL_CONNECTED=true`.
///
/// Ordering guarantees:
/// * Nothing is logged before consent. [run] is only called from the consent
///   button's callback.
/// * The pairing code received from the platform is passed straight to
///   [PairingTransport.pair] and is never logged. Any error text that reaches
///   the UI passes through [scrubSecrets].
/// * `session.connected` can only become true through
///   [AdbSession.connect], which requires the shell verification marker.
class AutopairFlow {
  AutopairFlow({
    required this.device,
    required this.session,
    required this.events,
    NotificationPrompt? promptNotifications,
    Duration? eventTimeout,
  }) : _promptNotifications =
           promptNotifications ?? device.requestNotificationPermission,
       _eventTimeout = eventTimeout ?? const Duration(seconds: 60);

  final DeviceController device;
  final AdbSession session;
  final AutopairEvents events;
  final NotificationPrompt _promptNotifications;
  final Duration _eventTimeout;

  /// Every side effect, in order. Reset by [run]; a declined consent leaves it
  /// empty forever.
  final List<FlowCall> calls = <FlowCall>[];

  AutopairState state = const AutopairState();

  final _states = StreamController<AutopairState>.broadcast();
  Stream<AutopairState> get states => _states.stream;

  bool _running = false;
  bool _aborted = false;

  void _emit(AutopairState next) {
    state = next;
    if (!_states.isClosed) _states.add(next);
  }

  /// Runs the whole flow. Safe to call again after a failure ("Retry").
  Future<AutopairResult> run() async {
    if (_running) return const AutopairFailure('Setup is already running');
    _running = true;
    _aborted = false;
    calls.clear();
    _emit(const AutopairState(busy: true));

    final subscription = events.autopairStream.listen(
      _onEvent,
      onError: (Object e) {
        _pending?.fail('Autopair event stream failed: $e', null);
      },
    );
    try {
      return await _run(subscription);
    } finally {
      await subscription.cancel();
      _running = false;
    }
  }

  Future<AutopairResult> _run(
    StreamSubscription<AutopairEvent> subscription,
  ) async {
    var completed = <AutopairStage>{};

    // 1. POST_NOTIFICATIONS. A refusal is reported, never worked around.
    calls.add(const FlowCall('permissions'));
    final granted = await device.notificationPermission();
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    if (!granted) {
      calls.add(const FlowCall('permissions.request'));
      final asked = await _promptNotifications();
      if (_aborted) return _fail('Setup cancelled.', completed: completed);
      if (!asked) {
        return _fail(
          'Notification permission was not granted. Ambient needs it to show '
          'the running notice and the hand-off card.',
          completed: completed,
        );
      }
    }
    completed = {...completed, AutopairStage.notifications};
    calls.add(const FlowCall('setup.start'));
    await session.platform.call<void>('setup.start');
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    _emit(
      AutopairState(
        stage: AutopairStage.accessibility,
        completed: completed,
        busy: true,
      ),
    );

    // 2. Accessibility.
    //
    // A null accessibility query lets the native coordinator decide.
    calls.add(const FlowCall('accessibility.enabled'));
    final accessibilityOn = await device.accessibilityEnabled();
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    if (accessibilityOn == false) {
      calls.add(const FlowCall('accessibility.open'));
      await device.openAccessibilitySettings();
      return _fail(
        'Accessibility is still off. Turn on "Ambient" in Settings, then '
        'press Retry.',
        completed: completed,
        stage: AutopairStage.accessibility,
      );
    }
    try {
      if (await session.tryFixedTcp()) {
        if (_aborted) return _fail('Setup cancelled.', completed: completed);
        completed = {
          ...completed,
          AutopairStage.accessibility,
          AutopairStage.connecting,
          AutopairStage.fixedTcp,
          AutopairStage.ready,
        };
        _emit(AutopairState(stage: AutopairStage.ready, completed: completed));
        return const AutopairSuccess('127.0.0.1', 5555);
      }
    } catch (error) {
      return _fail(scrubSecrets('$error'), completed: completed);
    }
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    final wifi = await session.platform.call<bool>('network.wifiAssociated');
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    if (wifi == false) {
      return _fail(
        'BOOTSTRAP_WIFI_REQUIRED: connect to any Wi-Fi for initial setup. '
        'After fixed-port setup succeeds, Ambient can use mobile data. A reboot may require bootstrap again.',
        completed: completed,
      );
    }

    // 3. Hand over to the native coordinator. A refusal here is almost always
    //    the accessibility service not being enabled, so it is routed to the
    //    system settings page with the platform's own wording preserved.
    calls.add(const FlowCall('autopair.start'));
    try {
      await session.platform.autopairStart();
      if (_aborted) return _fail('Setup cancelled.', completed: completed);
    } catch (error) {
      final message = scrubSecrets('$error');
      completed = {...completed};
      _emit(
        AutopairState(
          stage: AutopairStage.accessibility,
          completed: completed,
          error: message,
        ),
      );
      calls.add(const FlowCall('accessibility.open'));
      await device.openAccessibilitySettings();
      return AutopairFailure(
        message,
        manualHost: state.detectedHost,
        manualPairingPort: state.detectedPairingPort,
        manualConnectionPort: state.detectedConnectionPort,
      );
    }
    completed = {...completed, AutopairStage.accessibility};
    _emit(
      AutopairState(
        stage: AutopairStage.devOptions,
        completed: completed,
        busy: true,
      ),
    );

    // 4. Credentials, then the real pairing exchange.
    AutopairCredentialsEvent credentials;
    try {
      credentials = await _awaitEvent<AutopairCredentialsEvent>(subscription);
    } on AutopairFailure catch (failure) {
      return _fail(
        failure.message,
        completed: completed,
        treeDump: failure.treeDump,
      );
    } on AutopairNeedsUser catch (needs) {
      return _needsUser(needs.instruction, completed);
    }
    calls.add(FlowCall('credentials', {'host': credentials.credentials.host}));
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    completed = {
      ...completed,
      AutopairStage.devOptions,
      AutopairStage.wirelessDebugging,
      AutopairStage.readingCode,
    };

    _emit(
      AutopairState(
        stage: AutopairStage.pairing,
        completed: completed,
        busy: true,
      ),
    );
    try {
      calls.add(const FlowCall('pair'));
      // The code is used here and nowhere else. It is not logged, not stored,
      // and not included in any error text.
      await session.pair(
        '127.0.0.1',
        credentials.credentials.pairingPort,
        credentials.credentials.code,
      );
    } catch (error) {
      return _fail(
        scrubSecrets('$error'),
        completed: completed,
        host: credentials.credentials.host,
        pairingPort: credentials.credentials.pairingPort,
      );
    }

    // 5. Let the native side close the dialog before reading the connect port.
    calls.add(const FlowCall('autopair.confirmPaired'));
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    try {
      await _confirmPaired();
    } catch (error) {
      return _fail(
        scrubSecrets('$error'),
        completed: completed,
        host: credentials.credentials.host,
      );
    }

    // 6. The connection port comes only from the platform.
    AutopairConnectionPortEvent connection;
    try {
      connection = await _awaitEvent<AutopairConnectionPortEvent>(subscription);
    } on AutopairFailure catch (failure) {
      return _fail(
        failure.message,
        completed: completed,
        treeDump: failure.treeDump,
        host: credentials.credentials.host,
        pairingPort: credentials.credentials.pairingPort,
      );
    } on AutopairNeedsUser catch (needs) {
      return _needsUser(needs.instruction, completed);
    }
    completed = {...completed, AutopairStage.connecting};
    _emit(
      AutopairState(
        stage: AutopairStage.connecting,
        completed: completed,
        busy: true,
      ),
    );

    // 7. Connect + verify. `session.connected` is set only by the marker check
    //    inside AdbSession.connect; there is no shortcut in this file.
    calls.add(const FlowCall('connect'));
    if (_aborted) return _fail('Setup cancelled.', completed: completed);
    try {
      await session.connect(
        '127.0.0.1',
        connection.endpoint.port,
        publish: false,
      );
      if (_aborted) return _fail('Setup cancelled.', completed: completed);
      completed = {...completed, AutopairStage.connecting};
      _emit(
        AutopairState(
          stage: AutopairStage.fixedTcp,
          completed: completed,
          busy: true,
        ),
      );
      calls.add(const FlowCall('adb.tcpip', {'port': 5555}));
      await session.enableFixedTcp();
      if (_aborted) return _fail('Setup cancelled.', completed: completed);
    } catch (error) {
      return _fail(
        scrubSecrets('$error'),
        completed: completed,
        host: credentials.credentials.host,
        pairingPort: credentials.credentials.pairingPort,
        connectionPort: 5555,
      );
    }

    if (!session.connected) {
      return _fail(
        'The ADB shell did not confirm the verification marker, so Ambient is '
        'still disconnected.',
        completed: completed,
        host: credentials.credentials.host,
        connectionPort: connection.endpoint.port,
      );
    }

    completed = {...completed, AutopairStage.fixedTcp, AutopairStage.ready};
    _emit(AutopairState(stage: AutopairStage.ready, completed: completed));
    return const AutopairSuccess('127.0.0.1', 5555);
  }

  Future<void> _confirmPaired() => session.platform.autopairConfirmPaired();

  /// Aborts the native coordinator and clears any partially read state.
  Future<void> abort() async {
    _aborted = true;
    cancelPending();
    if (_running) await session.disconnect();
    calls.add(const FlowCall('autopair.abort'));
    try {
      await session.platform.autopairAbort();
    } catch (_) {
      // Abort is best effort: the flow is being torn down anyway.
    }
  }

  /// Recognises the platform's `treeDump` as the *failure* signal, so a dump
  /// alone (no matching resource ids) always ends in a manual-setup fallback
  /// rather than a hang.
  ///
  /// Events are buffered rather than dropped: the native coordinator can emit
  /// several events in one burst (for example `connectionPort` immediately
  /// after `credentials`), and an unbuffered single slot would silently lose
  /// every event that arrived while nothing was awaiting. Losing the
  /// connection port would strand the flow on a timeout instead of connecting.
  Future<T> _awaitEvent<T extends AutopairEvent>(
    StreamSubscription<AutopairEvent> subscription,
  ) async {
    final index = _buffer.indexWhere((event) => event is T);
    if (index >= 0) {
      return _buffer.removeAt(index) as T;
    }
    // A terminal event that arrived early must still end the flow with the
    // platform's own wording, not a generic timeout.
    final failure = _firstBuffered<AutopairErrorEvent>();
    if (failure != null) {
      throw AutopairFailure(
        scrubSecrets(failure.error),
        treeDump: failure.treeDump,
      );
    }
    final needsUser = _firstBuffered<AutopairRequiresUserActionEvent>();
    if (needsUser != null) {
      throw AutopairNeedsUser(needsUser.instruction);
    }
    final completer = Completer<T>();
    _pending = _Pending<T>(completer, subscription);
    try {
      return await completer.future.timeout(_eventTimeout);
    } on TimeoutException {
      throw AutopairFailure(
        'The phone did not report the next setup step within '
        '${_eventTimeout.inSeconds}s. Falling back to manual setup.',
      );
    } finally {
      _pending = null;
    }
  }

  _Pending<AutopairEvent>? _pending;

  /// Events that arrived before anything was awaiting them, oldest first.
  final List<AutopairEvent> _buffer = <AutopairEvent>[];

  /// Bounded so a misbehaving platform cannot grow this without limit.
  static const int _maxBufferedEvents = 32;

  void _onEvent(AutopairEvent event) {
    switch (event) {
      case AutopairStepEvent(:final step):
        _noteStep(step);
      case AutopairRequiresUserActionEvent(:final instruction):
        if (_pending == null) {
          _bufferEvent(event);
        } else {
          _pending?.needsUser(instruction);
        }
      case AutopairErrorEvent(:final error, :final treeDump):
        if (error.contains('SETUP_CANCELLED')) {
          _aborted = true;
          unawaited(session.disconnect());
        }
        if (_pending == null) {
          _bufferEvent(event);
        } else {
          _pending?.fail(error, treeDump);
        }
      case AutopairCredentialsEvent():
      case AutopairConnectionPortEvent():
        if (_pending == null) {
          _bufferEvent(event);
        } else {
          _pending?.deliver(event);
        }
    }
  }

  void _bufferEvent(AutopairEvent event) {
    if (_buffer.length >= _maxBufferedEvents) _buffer.removeAt(0);
    _buffer.add(event);
  }

  /// Removes and returns the oldest buffered event of type [E], if any.
  E? _firstBuffered<E extends AutopairEvent>() {
    final index = _buffer.indexWhere((event) => event is E);
    return index < 0 ? null : _buffer.removeAt(index) as E;
  }

  /// Advances the visible stage as native progress arrives. Steps are only
  /// marked complete once the platform says they happened.
  void _noteStep(AutopairStep step) {
    final current = state;
    var completed = {...current.completed};
    AutopairStage? active;
    switch (step) {
      case AutopairStep.enablingDevOptions:
        active = AutopairStage.devOptions;
      case AutopairStep.wirelessDebugging:
        completed.add(AutopairStage.devOptions);
        active = AutopairStage.wirelessDebugging;
      case AutopairStep.readingCode:
        completed
          ..add(AutopairStage.devOptions)
          ..add(AutopairStage.wirelessDebugging);
        active = AutopairStage.readingCode;
      case AutopairStep.waitingForDart:
        active = AutopairStage.pairing;
      case AutopairStep.connectionPort:
        active = AutopairStage.connecting;
      case AutopairStep.done:
        completed.add(AutopairStage.connecting);
        active = AutopairStage.fixedTcp;
    }
    _emit(current.copyWith(stage: active, completed: completed));
  }

  AutopairResult _fail(
    String message, {
    required Set<AutopairStage> completed,
    AutopairStage? stage,
    String? treeDump,
    String? host,
    int? pairingPort,
    int? connectionPort,
  }) {
    final safe = scrubSecrets(message);
    _emit(
      AutopairState(
        stage: stage ?? state.stage,
        completed: completed,
        error: safe,
        treeDump: treeDump,
        detectedHost: host ?? state.detectedHost,
        detectedPairingPort: pairingPort ?? state.detectedPairingPort,
        detectedConnectionPort: connectionPort ?? state.detectedConnectionPort,
      ),
    );
    return AutopairFailure(
      safe,
      treeDump: treeDump,
      manualHost: host ?? state.detectedHost,
      manualPairingPort: pairingPort ?? state.detectedPairingPort,
      manualConnectionPort: connectionPort ?? state.detectedConnectionPort,
    );
  }

  AutopairResult _needsUser(String instruction, Set<AutopairStage> completed) {
    final safe = scrubSecrets(instruction);
    _emit(
      AutopairState(
        stage: state.stage,
        completed: completed,
        instruction: safe,
        detectedHost: state.detectedHost,
        detectedPairingPort: state.detectedPairingPort,
        detectedConnectionPort: state.detectedConnectionPort,
      ),
    );
    return AutopairNeedsUser(safe);
  }

  /// True once [abort] has been called for the current attempt.
  bool get aborted => _aborted;

  /// Forces the pending wait to fail. Used when the user backs out mid-flow.
  void cancelPending([String reason = 'Setup cancelled by the user.']) {
    _pending?.fail(reason, null);
  }

  Future<void> dispose() async {
    await abort();
    await _states.close();
  }
}

class _Pending<T extends AutopairEvent> {
  _Pending(this.completer, this._subscription);
  final Completer<T> completer;
  // Retained so the subscription is kept alive for the duration of the wait.
  // ignore: unused_field
  final StreamSubscription<AutopairEvent> _subscription;

  void deliver(AutopairEvent event) {
    if (completer.isCompleted) return;
    if (event is T) {
      completer.complete(event);
    }
  }

  void fail(String message, String? treeDump) {
    if (completer.isCompleted) return;
    completer.completeError(
      AutopairFailure(scrubSecrets(message), treeDump: treeDump),
    );
  }

  void needsUser(String instruction) {
    if (completer.isCompleted) return;
    completer.completeError(AutopairNeedsUser(scrubSecrets(instruction)));
  }
}
