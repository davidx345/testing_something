import 'dart:convert';
import 'dart:io';

import 'package:flutter_adb/flutter_adb.dart';

typedef AdbServiceRequest = Future<String> Function(
  AdbConnection connection,
  String service,
);
typedef AdbTcpPortProbe = Future<bool?> Function();

/// A closed TCP socket proves shutdown; an acknowledgment alone does not.
Future<bool?> adbTcpPortOpen() async {
  Socket? socket;
  try {
    socket = await Socket.connect(
      '127.0.0.1',
      5555,
      timeout: const Duration(milliseconds: 500),
    );
    return true;
  } on SocketException catch (error) {
    return {61, 111, 10061}.contains(error.osError?.errorCode) ? false : null;
  } finally {
    socket?.destroy();
  }
}

/// Opens an authenticated adbd service. tcpip: is an ADB OPEN destination, not a shell command.
Future<String> requestAdbService(
  AdbConnection connection,
  String service,
) async {
  if (service != 'tcpip:5555' && service != 'usb:') {
    throw ArgumentError('Unsupported ADB mode service');
  }
  final stream = await connection
      .open('$service\u0000')
      .timeout(const Duration(seconds: 5));
  try {
    final bytes = await stream.onPayload
        .fold<List<int>>([], (output, chunk) {
          if (output.length + chunk.length > 4096) {
            throw StateError('ADB mode response exceeds 4 KiB');
          }
          return output..addAll(chunk);
        })
        .timeout(const Duration(seconds: 5));
    return utf8.decode(bytes, allowMalformed: true).trim();
  } finally {
    if (!stream.isClosed) {
      await stream.sendClose().timeout(const Duration(seconds: 1));
    }
  }
}
