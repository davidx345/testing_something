import 'dart:async';

import 'package:flutter/services.dart';

class PlatformApi {
  static const methods = MethodChannel('ambient/platform');
  static const shell = MethodChannel('ambient/shell');
  static const events = EventChannel('ambient/events');

  Future<T?> call<T>(String method, [Map<String, Object?>? arguments]) =>
      methods.invokeMethod<T>(method, arguments);
  Future<void> log(String line) async => call<void>('log', {'line': line});
  Future<bool> notifications() async => await call<bool>('permissions') == true;
}
