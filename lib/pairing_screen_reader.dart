/// Reads pair-screen data out of an accessibility node dump.
///
/// Mirrors `PairingScreenParser.kt` on the Kotlin side, but exists in Dart so
/// the matching rules are covered by the fast test suite and so a malformed
/// payload from the platform is rejected before it reaches `flutter_adb`.
///
/// Matching is **text-first, resource id second** — deliberately. Resource ids
/// differ between MIUI, HyperOS, Samsung, Pixel and stock Android, whereas the
/// visible labels are far more stable ("Pair device with pairing code",
/// "IP address & Port", "Wi-Fi pairing code").
class PairingScreenReader {
  const PairingScreenReader();

  /// A node as the platform reports it.
  static List<PairingNode> parseNodes(Object? raw) {
    if (raw is! List) return const <PairingNode>[];
    final nodes = <PairingNode>[];
    for (final entry in raw) {
      if (entry is! Map) continue;
      final map = Map<Object?, Object?>.from(entry);
      final text = map['text'];
      final viewId = map['viewId'];
      nodes.add(
        PairingNode(
          text: text is String ? text : null,
          viewId: viewId is String ? viewId : null,
        ),
      );
    }
    return nodes;
  }

  /// Pulls IP + pairing port + code from the pairing popup.
  static PairingCredentials readPairingDialog(List<PairingNode> nodes) {
    String? host;
    int? pairingPort;
    String? code;

    for (final node in nodes) {
      final text = node.text?.trim() ?? '';
      if (text.isEmpty) continue;

      // "192.168.1.20:37000" or "IP address & Port: 192.168.1.20:37000"
      final withPort = RegExp(r'(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})')
          .firstMatch(text);
      if (withPort != null) {
        host ??= withPort.group(1);
        pairingPort ??= int.tryParse(withPort.group(2)!);
        continue;
      }

      // A bare IPv4 (the popup shows the address and port separately on some ROMs).
      final bareIp = RegExp(r'\b(\d{1,3}(?:\.\d{1,3}){3})\b').firstMatch(text);
      if (bareIp != null) host ??= bareIp.group(1);

      // A standalone 6-digit code, but only when it is not part of an IP:port.
      if (code == null && RegExp(r'^\d{6}$').hasMatch(text)) {
        code = text;
        continue;
      }

      // "Wi-Fi pairing code: 123456"
      final labelledCode = RegExp(
        r'(?:pairing\s*code|wifi\s*pairing\s*code)\D*(\d{5,6})',
        caseSensitive: false,
      ).firstMatch(text);
      if (labelledCode != null) {
        code = labelledCode.group(1)!.padLeft(6, '0');
      }
    }
    return PairingCredentials(host: host, pairingPort: pairingPort, code: code);
  }

  /// Pulls the connection port from the main Wireless debugging screen.
  ///
  /// [pairingPort] is refused on purpose: returning it would silently produce
  /// the exact "pairing port == connection port" failure this app already hit.
  static int? readConnectionPort(List<PairingNode> nodes, {int? pairingPort}) {
    for (final node in nodes) {
      final text = node.text?.trim() ?? '';
      if (text.isEmpty) continue;
      final match = RegExp(r'(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})')
          .firstMatch(text);
      if (match == null) continue;
      final port = int.tryParse(match.group(2)!);
      if (port == null || port < 1 || port > 65535) continue;
      if (pairingPort != null && port == pairingPort) continue;
      return port;
    }
    return null;
  }

  /// Also recovers the host from the main screen, so the user is not asked for it.
  static String? readHost(List<PairingNode> nodes) {
    for (final node in nodes) {
      final text = node.text?.trim() ?? '';
      final match = RegExp(r'\b(\d{1,3}(?:\.\d{1,3}){3})\b').firstMatch(text);
      if (match != null) return match.group(1);
    }
    return null;
  }

  /// True when a dump looks like the pairing popup rather than the main screen.
  static bool looksLikePairingDialog(List<PairingNode> nodes) {
    for (final node in nodes) {
      final text = (node.text ?? '').toLowerCase();
      if (text.contains('wifi pairing code') ||
          text.contains('wi-fi pairing code') ||
          text.contains('pairing code')) {
        return true;
      }
    }
    return false;
  }

  /// True when a dump looks like the main Wireless debugging screen.
  static bool looksLikeMainScreen(List<PairingNode> nodes) {
    for (final node in nodes) {
      final text = (node.text ?? '').toLowerCase();
      if (text.contains('ip address & port') ||
          text.contains('ip address and port') ||
          text.contains('wireless debugging')) {
        return true;
      }
    }
    return false;
  }
}

class PairingNode {
  const PairingNode({this.text, this.viewId});
  final String? text;
  final String? viewId;
}

class PairingCredentials {
  const PairingCredentials({this.host, this.pairingPort, this.code});

  final String? host;
  final int? pairingPort;
  final String? code;

  bool get isComplete => host != null && pairingPort != null && code != null;
}
