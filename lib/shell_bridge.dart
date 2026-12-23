import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter_adb/flutter_adb.dart';

class ShellResult {
  const ShellResult(this.exitCode, this.output);
  final int exitCode;
  final String output;
  Map<String, Object> toMap() => {'exitCode': exitCode, 'output': output};
}

class CommandCapture {
  CommandCapture(this.marker);
  final String marker;
  final result = Completer<ShellResult>();
  String _buffer = '';
  void add(String text) {
    if (result.isCompleted) return;
    _buffer += text;
    if (_buffer.length > 1048576) {
      fail(StateError('Shell output exceeds 1 MiB'));
      return;
    }
    final end = RegExp('(?:^|\\r?\\n)${RegExp.escape(marker)}(-?[0-9]+)\\r?\\n')
        .firstMatch(_buffer);
    if (end != null) {
      result.complete(
        ShellResult(int.parse(end.group(1)!), _buffer.substring(0, end.start)),
      );
    }
  }

  void fail(Object error) {
    if (!result.isCompleted) result.completeError(error);
  }
}

class ShellBridge {
  ShellBridge(this.connection);
  final AdbConnection connection;
  AdbStream? _shell;
  StreamSubscription<String>? _subscription;
  CommandCapture? _pending;
  Future<void> _tail = Future<void>.value();
  bool _closed = false;

  Future<void> open() async {
    _shell = await connection.openShell();
    _subscription = _shell!.onPayload
        .map<List<int>>((value) => value)
        .transform(const Utf8Decoder(allowMalformed: true))
        .listen(
          (text) => _pending?.add(text),
          onError: (Object error) => _pending?.fail(error),
          onDone: () => _pending?.fail(StateError('ADB shell channel closed')),
        );
  }

  Future<ShellResult> exec(String command) {
    if (command.trim().isEmpty || command.length > 4096) {
      throw ArgumentError('Invalid shell command');
    }
    final completed = Completer<ShellResult>();
    _tail = _tail.then((_) async {
      try {
        completed.complete(await _execute(command));
      } catch (error, stack) {
        completed.completeError(error, stack);
      }
    });
    return completed.future;
  }

  Future<ShellResult> _execute(String command) async {
    if (_closed || _shell == null || _shell!.isClosed) {
      throw StateError('ADB shell is disconnected');
    }
    final nonce = List.generate(
      12,
      (_) => Random.secure().nextInt(256).toRadixString(16).padLeft(2, '0'),
    ).join();
    final capture = CommandCapture('__AMBIENT_EXIT_${nonce}__');
    capture.result.future.ignore(); // The awaiting caller still receives errors; avoid an early unhandled error during writes.
    _pending = capture;
    try {
      final script =
          "($command); _ambient_status=\$?; printf '\\n${capture.marker}%d\\n' \"\$_ambient_status\"\n";
      if (!await _shell!
          .writeString(script)
          .timeout(const Duration(seconds: 10))) {
        throw StateError('ADB shell refused command');
      }
      return await capture.result.future.timeout(const Duration(seconds: 20));
    } finally {
      _pending = null;
    }
  }

  Future<bool> launchOnDisplay(String component, int displayId) async {
    if (displayId < 0 ||
        !RegExp(r'^[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+$').hasMatch(component)) {
      throw ArgumentError('Invalid display or component');
    }
    final result = await exec("am start --display $displayId -n '$component'");
    return result.exitCode == 0 &&
        !result.output.contains('Error:') &&
        !result.output.contains('Exception');
  }

  Future<void> close() async {
    if (_closed) return;
    _closed = true;
    _pending?.fail(StateError('ADB shell stopped'));
    await _subscription?.cancel();
    if (_shell != null && !_shell!.isClosed) {
      await _shell!.sendClose().timeout(const Duration(seconds: 2));
    }
  }
}
