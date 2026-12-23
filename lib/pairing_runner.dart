import 'dart:async';
import 'dart:isolate';

import 'package:flutter_adb/flutter_adb.dart';

class PairingOutcome {
  const PairingOutcome(this.success, this.error);
  final bool success;
  final String? error;
}

class _Job {
  const _Job(this.reply, this.host, this.port, this.code, this.key);
  final SendPort reply;
  final String host;
  final int port;
  final String code;
  final Map<String, String> key;
}

/// A separate isolate lets cancellation terminate all sockets owned by the pairing operation.
class PairingRunner {
  Isolate? _worker;
  Completer<PairingOutcome>? _result;
  bool _cancelled = false;

  Future<PairingOutcome> pair(
    String host,
    int port,
    String code,
    AdbCrypto crypto,
  ) async {
    if (_result != null) throw StateError('Pairing already running');
    _cancelled = false;
    final messages = ReceivePort();
    final errors = ReceivePort();
    final result = Completer<PairingOutcome>();
    _result = result;
    messages.listen((dynamic event) {
      final data = Map<String, dynamic>.from(event as Map);
      if (!result.isCompleted) {
        result.complete(
          PairingOutcome(data['success'] == true, data['error'] as String?),
        );
      }
    });
    errors.listen((dynamic event) {
      if (!result.isCompleted) {
        result.complete(
          PairingOutcome(false, (event as List).first.toString()),
        );
      }
    });
    try {
      _worker = await Isolate.spawn(
        _pair,
        _Job(
          messages.sendPort,
          host,
          port,
          code,
          crypto.exportKeyPairForStorage(),
        ),
        onError: errors.sendPort,
      );
      if (_cancelled) throw StateError('PAIRING_CANCELLED');
      return await result.future.timeout(const Duration(seconds: 30));
    } finally {
      _worker?.kill(priority: Isolate.immediate);
      _worker = null;
      _result = null;
      messages.close();
      errors.close();
    }
  }

  void cancel() {
    _cancelled = true;
    _worker?.kill(priority: Isolate.immediate);
    final result = _result;
    if (result != null && !result.isCompleted) {
      result.complete(PairingOutcome(false, 'PAIRING_CANCELLED'));
    }
  }

  static Future<void> _pair(_Job job) async {
    String? diagnostic;
    try {
      final crypto = AdbCrypto(
        keyPair: AdbCrypto.keyPairFromStorageMap(job.key),
        adbKeyName: 'ambient@android',
      );
      final success = await runZoned<Future<bool>>(
        () => AdbPairing.pair(
          job.host,
          job.port,
          job.code,
          crypto,
          verbose: true,
        ),
        zoneSpecification: ZoneSpecification(
          print: (self, parent, zone, line) {
            // Never forward verbose packet dumps, key logs, pairing codes, or private key material.
            if (line.startsWith('Pairing failed:') ||
                line.startsWith('Pairing protocol error:') ||
                line.startsWith('Failed to read')) {
              diagnostic = line;
            }
          },
        ),
      );
      job.reply.send({
        'success': success,
        'error': success
            ? null
            : diagnostic ??
                  'AdbPairing.pair returned false without an error diagnostic',
      });
    } catch (error) {
      job.reply.send({'success': false, 'error': error.toString()});
    }
    Isolate.exit();
  }
}
