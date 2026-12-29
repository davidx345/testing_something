import 'package:material_ui/material_ui.dart';

import 'platform_api.dart';

Future<bool> ensurePlannerKey(
  BuildContext context,
  PlatformApi platform,
) async {
  final status = await platform.call<Map<dynamic, dynamic>>('ai.status');
  if (status?['configured'] == true) return true;
  if (!context.mounted) return false;
  var entered = '';
  try {
    final key = await showDialog<String>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Set your OpenAI key for testing'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Text(
              'Task planning sends your request and redacted bank controls to OpenAI. Saved login details, transaction PINs and OTPs stay on this phone.',
            ),
            TextField(
              onChanged: (value) => entered = value,
              obscureText: true,
              autocorrect: false,
              enableSuggestions: false,
              decoration: const InputDecoration(labelText: 'OpenAI API key'),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, entered.trim()),
            child: const Text('Save encrypted key'),
          ),
        ],
      ),
    );
    if (key == null || key.isEmpty) return false;
    await platform.call<void>('ai.save', {'key': key});
    return true;
  } finally {
    entered = '';
  }
}
