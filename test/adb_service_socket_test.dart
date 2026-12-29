import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

import 'package:ambient_android/adb_service.dart';
import 'package:flutter_adb/adb_protocol.dart';
import 'package:flutter_adb/flutter_adb.dart';
import 'package:flutter_test/flutter_test.dart';

/// Exercises the real flutter_adb OPEN/WRTE/OKAY/CLSE path against a local protocol peer.
/// This is a transport test, not evidence of real-device pairing or OEM behavior.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('mode request sends a null-terminated ADB service and receives its response', () async {
    final key = await Isolate.run(() => AdbCrypto().exportKeyPairForStorage());
    final crypto = AdbCrypto(keyPair: AdbCrypto.keyPairFromStorageMap(key));
    final server = await ServerSocket.bind(InternetAddress.loopbackIPv4, 0);
    final clients = <Socket>[];
    final timers = <Timer>[];
    final destination = Completer<String>();
    final listener = server.listen((socket) {
      clients.add(socket);
      final buffer = <int>[];
      socket.listen((chunk) {
        buffer.addAll(chunk);
        while (buffer.length >= 24) {
          final header = ByteData.sublistView(
            Uint8List.fromList(buffer.sublist(0, 24)),
          );
          final length = header.getUint32(12, Endian.little);
          if (buffer.length < 24 + length) break;
          final command = header.getUint32(0, Endian.little);
          final local = header.getUint32(4, Endian.little);
          final payload = buffer.sublist(24, 24 + length);
          buffer.removeRange(0, 24 + length);
          if (command == AdbProtocol.CMD_CNXN) {
            timers.add(
              Timer(const Duration(milliseconds: 10), () {
                socket.add(
                  AdbProtocol.generateMessage(
                    AdbProtocol.CMD_CNXN,
                    AdbProtocol.CONNECT_VERSION,
                    4096,
                    utf8.encode('device::\u0000'),
                  ),
                );
              }),
            );
          } else if (command == AdbProtocol.CMD_OPEN) {
            destination.complete(utf8.decode(payload));
            timers.add(
              Timer(const Duration(milliseconds: 10), () {
                socket.add(AdbProtocol.generateReady(7, local));
              }),
            );
            timers.add(
              Timer(const Duration(milliseconds: 40), () {
                socket.add(
                  AdbProtocol.generateWrite(
                    7,
                    local,
                    utf8.encode('restarting in TCP mode port: 5555\n'),
                  ),
                );
              }),
            );
          } else if (command == AdbProtocol.CMD_OKAY) {
            final remote = header.getUint32(8, Endian.little);
            socket.add(AdbProtocol.generateClose(remote, local));
          }
        }
      });
    });
    final connection = AdbConnection('127.0.0.1', server.port, crypto);
    try {
      expect(await connection.connect(), true);
      expect(
        await requestAdbService(connection, 'tcpip:5555'),
        'restarting in TCP mode port: 5555',
      );
      expect(await destination.future, 'tcpip:5555\u0000');
    } finally {
      await connection.disconnect();
      for (final timer in timers) {
        timer.cancel();
      }
      for (final client in clients) {
        client.destroy();
      }
      await listener.cancel();
      await server.close();
    }
  });
}
