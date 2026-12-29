import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'adb_session.dart';
import 'autopair_flow.dart';
import 'bank_api.dart';
import 'platform_api.dart';
import 'planner_key_prompt.dart';

class BankSetupScreen extends StatefulWidget {
  const BankSetupScreen({
    super.key,
    required this.platform,
    required this.session,
    required this.onManualSetup,
  });
  final PlatformApi platform;
  final AdbSession session;
  final void Function(AdbSession) onManualSetup;
  @override
  State<BankSetupScreen> createState() => _BankSetupScreenState();
}

class _BankSetupScreenState extends State<BankSetupScreen>
    with WidgetsBindingObserver {
  late final api = BankApi(widget.platform);
  final login = TextEditingController();
  final password = TextEditingController();
  final search = TextEditingController();
  final task = TextEditingController();
  final otp = TextEditingController();
  final lines = <String>[];
  List<InstalledBankApp> apps = [];
  InstalledBankApp? selected;
  bool busy = false, saved = false, started = false, setupFailed = false;
  bool smsConsent = true;
  bool otpCompleted = false, smsApprovalPending = false;
  bool waitingForAccessibility = false;
  bool cancelled = false;
  final submittedLoginStages = <String>{};
  String? smsToken;
  Timer? observation;
  int loginAttempts = 0;
  String? savedHint;
  String status = 'Choose the bank app you already use.';
  Map<dynamic, dynamic>? report, handoff;
  StreamSubscription<dynamic>? events;
  AutopairFlow? flow;
  int epoch = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    events = PlatformApi.eventStream.listen((dynamic value) {
      if (!mounted || value is! Map) return;
      if (value['type'] == 'handoff') {
        setState(() => handoff = value);
        observeSoon();
      } else if (value['type'] == 'otp') {
        if (!started || cancelled) return;
        smsApprovalPending = value['status'] == 'SMS_APPROVAL_REQUIRED';
        setState(
          () => status = value['status'] == 'OTP_ENTERED'
              ? 'OTP entered locally. Checking the bank…'
              : '${value['status']}: ${value['reason'] ?? ''}',
        );
        if (value['status'] == 'OTP_ENTERED') {
          otpCompleted = true;
          otp.clear();
          observeSoon();
        }
      } else if (value['type'] == 'log' && value['line'] is String) {
        final line = value['line'] as String;
        if (line == 'SERVICE_STOPPED' ||
            line.startsWith('ACCESSIBILITY_REVOKED') ||
            line.startsWith('AGENT_CANCELLED')) {
          epoch++;
          cancelled = true;
          setupFailed = false;
          waitingForAccessibility = false;
          observation?.cancel();
          otp.clear();
          setState(() {
            started = false;
            report = null;
          });
        }
        if (line.startsWith('AGENT_') ||
            line.startsWith('HANDOFF_') ||
            line.startsWith('SHELL_CONNECTED')) {
          append(line);
        }
      }
    }, onError: (Object error) => append('Status unavailable: $error'));
    unawaited(
      run(() async {
        final values = await api.installed();
        if (mounted) {
          setState(() {
            apps = values;
            if (apps.isEmpty) {
              status = 'Install your bank app, then refresh this list.';
            }
          });
        }
      }),
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      setState(() {});
      if (smsApprovalPending) {
        Future<void>.delayed(const Duration(milliseconds: 200), () async {
          if (!mounted || !smsApprovalPending) return;
          try {
            await widget.platform.call<void>('otp.approveSms');
            smsApprovalPending = false;
          } catch (error) {
            if (mounted) {
              setState(() => status = 'Approve the OTP message here: $error');
            }
          }
        });
      }
      if (waitingForAccessibility && !busy && saved && !started) {
        unawaited(() async {
          if (await widget.platform.accessibilityEnabled() == true &&
              mounted &&
              waitingForAccessibility &&
              !busy) {
            waitingForAccessibility = false;
            await run(setupPhone);
          }
        }());
      }
    }
  }

  void append(String line) {
    if (mounted) {
      setState(() {
        lines.add(line);
        if (lines.length > 150) lines.removeAt(0);
      });
    }
  }

  Future<void> run(Future<void> Function() action) async {
    if (busy) return;
    cancelled = false;
    setState(() => busy = true);
    try {
      await action();
    } catch (error) {
      if (mounted && !cancelled) {
        setState(() => status = 'Could not finish: $error');
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> choose(InstalledBankApp app) async {
    login.clear();
    password.clear();
    otp.clear();
    smsToken = null;
    loginAttempts = 0;
    submittedLoginStages.clear();
    otpCompleted = false;
    setState(() {
      selected = app;
      saved = false;
      savedHint = null;
      report = null;
    });
    final metadata = await api.select(app.packageName);
    if (mounted) {
      setState(() {
        saved = metadata['saved'] == true;
        savedHint = metadata['loginHint'] as String?;
        smsConsent = !saved || metadata['smsConsent'] == true;
        status = saved
            ? 'Encrypted login saved for ${app.name} ($savedHint).'
            : 'Enter the login details you normally use in ${app.name}.';
      });
    }
  }

  Future<void> saveAndSetup() async {
    final current = epoch;
    final app = selected;
    if (app == null) throw StateError('Choose your bank app first');
    final metadata = await api.save(
      app.packageName,
      login.text,
      password.text,
      consent: true,
      smsConsent: smsConsent,
    );
    login.clear();
    password.clear();
    if (!mounted || current != epoch || cancelled) return;
    setState(() {
      saved = true;
      savedHint = metadata['loginHint'] as String?;
      status = 'Login encrypted on this device.';
    });
    await setupPhone();
  }

  Future<void> setupPhone() async {
    final current = epoch;
    if (widget.session.connected) {
      setState(() {
        setupFailed = false;
        status = 'Phone connected. Start the bank test.';
      });
      if (saved && !started) await startTest();
      return;
    }
    if (!await widget.platform.notifications()) {
      throw StateError('Allow notifications before setup');
    }
    if (!mounted || current != epoch || cancelled) return;
    waitingForAccessibility =
        await widget.platform.accessibilityEnabled() != true;
    if (!mounted || current != epoch || cancelled) return;
    await widget.platform.call<void>('setup.start');
    if (!mounted || current != epoch || cancelled) return;
    final attempt = AutopairFlow(
      device: widget.platform,
      session: widget.session,
      events: widget.platform,
    );
    flow = attempt;
    final subscription = attempt.states.listen((value) {
      if (mounted && current == epoch && !cancelled) {
        setState(
          () => status = value.instruction ?? value.error ?? value.stage.label,
        );
      }
    });
    try {
      final result = await attempt.run();
      if (mounted && current == epoch && !cancelled) {
        setState(() {
          setupFailed = result is! AutopairSuccess;
          if (result is AutopairSuccess) {
            status = 'Phone connected. Start the bank test.';
          }
        });
      }
    } finally {
      await subscription.cancel();
      await attempt.dispose();
      if (identical(flow, attempt)) flow = null;
    }
    if (mounted &&
        current == epoch &&
        !cancelled &&
        saved &&
        widget.session.connected &&
        !started) {
      await startTest();
    }
  }

  Future<void> inspect() async {
    final current = epoch;
    final value = await api.inspect();
    if (!mounted || current != epoch) return;
    setState(() {
      report = value;
      status =
          value['reason'] as String? ??
          'Screen inspected. Confirm before filling your saved login.';
    });
    for (final line in (value['lines'] as List<dynamic>? ?? [])) {
      if (line is String) append(line);
    }
    final challenge = value['otpToken'];
    final stage = (value['fields'] as List<dynamic>? ?? []).join('|');
    if (challenge == null && otpCompleted && handoff != null) {
      await widget.platform.call<void>('agent.resume', {
        'token': handoff!['token'],
      });
      if (mounted) {
        setState(() {
          otpCompleted = false;
          handoff = null;
        });
      }
    }
    if (challenge is String &&
        smsConsent &&
        smsToken != challenge &&
        value['otpPayment'] != true) {
      smsToken = challenge;
      try {
        await widget.platform.call<void>('otp.listen', {'token': challenge});
      } catch (error) {
        if (mounted) {
          setState(
            () => status = 'SMS OTP unavailable; provide the OTP here: $error',
          );
        }
      }
    } else if (value['canFill'] == true &&
        saved &&
        loginAttempts < 3 &&
        !submittedLoginStages.contains(stage)) {
      loginAttempts++;
      try {
        final filled = await api.fill(
          value['token'] as String,
          confirmed: true,
        );
        append(
          'LOGIN_FIELDS_FILLED=${filled['filled']} LOGIN_SUBMITTED=${filled['submitted']}',
        );
        if (((filled['filled'] as num?)?.toInt() ?? 0) > 0 ||
            filled['typingRequested'] == true) {
          submittedLoginStages.add(stage);
        }
        if (filled['typingRequested'] == true) {
          if (mounted) {
            setState(
              () => status = 'Keyboard input requested, but the bank did not expose verification. No login success is assumed.',
            );
          }
        }
        if (mounted && filled['typingRequested'] != true) {
          setState(() => status = 'Login input completed. Checking the bank…');
        }
        observeSoon();
      } catch (error) {
        if (mounted) {
          setState(() => status = 'Login input could not be verified: $error');
        }
        if (loginAttempts < 3) observeSoon();
      }
    }
  }

  void observeSoon() {
    observation?.cancel();
    observation = Timer(const Duration(seconds: 1), () {
      if (!mounted || !started) return;
      if (busy) {
        observeSoon();
        return;
      }
      unawaited(run(inspect));
    });
  }

  Future<void> startTest() async {
    final expected = epoch;
    if (!await widget.platform.notifications()) {
      throw StateError('Allow notifications before starting');
    }
    if (!mounted || expected != epoch || cancelled) return;
    final current = ++epoch;
    loginAttempts = 0;
    submittedLoginStages.clear();
    otpCompleted = false;
    smsToken = null;
    final value = await api.start();
    if (!mounted || current != epoch) return;
    setState(() {
      started = true;
      status = 'Waiting for ${selected!.name} to render…';
    });
    append('BANK_DISPLAY_ID=${value['displayId']}');
    await Future<void>.delayed(const Duration(seconds: 3));
    if (mounted && current == epoch) await inspect();
  }

  Future<void> fill() async {
    final snapshot = report;
    if (snapshot?['canFill'] != true || !saved) {
      throw StateError('Inspect a readable login screen first');
    }
    final fields = (snapshot!['fields'] as List<dynamic>? ?? []).join(', ');
    final approved = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('Confirm login to ${selected!.name}'),
        content: Text(
          'Fill your saved $fields${snapshot['canSubmit'] == true ? ' and tap Login / Sign in' : ''}? OTP and payment authorization stay with you.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Confirm autofill'),
          ),
        ],
      ),
    );
    if (approved != true || !mounted) return;
    final value = await api.fill(snapshot['token'] as String, confirmed: true);
    append(
      'LOGIN_FIELDS_FILLED=${value['filled']} LOGIN_SUBMITTED=${value['submitted']}',
    );
    setState(() {
      report = null;
      status =
          'Login controls filled. Inspect the bank again to check the result.';
    });
  }

  Future<void> stop() async {
    epoch++;
    cancelled = true;
    waitingForAccessibility = false;
    setupFailed = false;
    observation?.cancel();
    otp.clear();
    await flow?.dispose();
    try {
      await api.stop();
    } finally {
      await widget.platform.call<void>('service.stop');
      if (mounted) {
        setState(() {
          started = false;
          report = null;
          handoff = null;
          status = 'Test stopped.';
        });
      }
    }
  }

  Widget action(
    String title,
    Future<void> Function() callback, {
    bool enabled = true,
  }) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 4),
    child: OutlinedButton(
      onPressed: busy || !enabled ? null : () => run(callback),
      child: Text(title),
    ),
  );
  @override
  Widget build(BuildContext context) {
    final matches = apps
        .where(
          (app) => app.name.toLowerCase().contains(search.text.toLowerCase()),
        )
        .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('Set up your bank'),
        actions: [
          TextButton(
            onPressed: () async {
              try {
                await stop();
              } catch (error) {
                append('Stop failed: $error');
              }
            },
            child: const Text('Stop'),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text(
            'Use your installed bank app. Login stays encrypted here and is used automatically when you start this bank session. OTPs are never saved; SMS access uses approval for one message.',
          ),
          const SizedBox(height: 12),
          TextField(
            controller: search,
            enabled: !busy && !started,
            onChanged: (_) => setState(() {}),
            decoration: const InputDecoration(labelText: 'Find your bank app'),
          ),
          if (!started)
            RadioGroup<String>(
              groupValue: selected?.packageName,
              onChanged: (value) {
                if (value == null || busy) return;
                unawaited(
                  run(
                    () => choose(
                      apps.firstWhere((app) => app.packageName == value),
                    ),
                  ),
                );
              },
              child: Column(
                children: [
                  for (final app in matches.take(30))
                    RadioListTile<String>(
                      value: app.packageName,
                      title: Text(app.name),
                      enabled: !busy,
                    ),
                ],
              ),
            ),
          action('Refresh installed apps', () async {
            final values = await api.installed();
            if (mounted) setState(() => apps = values);
          }, enabled: !started),
          if (selected != null) ...[
            const Divider(),
            Text('Selected: ${selected!.name}'),
            if (saved) Text('Encrypted login saved ($savedHint).'),
            TextField(
              controller: login,
              enabled: !busy && !started,
              autocorrect: false,
              enableSuggestions: false,
              onChanged: (_) => setState(() {}),
              decoration: const InputDecoration(
                labelText: 'Phone, email or login ID',
              ),
            ),
            TextField(
              controller: password,
              enabled: !busy && !started,
              obscureText: true,
              autocorrect: false,
              enableSuggestions: false,
              onChanged: (_) => setState(() {}),
              decoration: const InputDecoration(
                labelText: 'Login password / PIN',
              ),
            ),
            const Text(
              'Saving these details authorizes encrypted local storage and automatic login in this selected bank when you start its session.',
            ),
            action(
              saved ? 'Update encrypted login' : 'Save login & set up phone',
              saveAndSetup,
              enabled:
                  login.text.trim().isNotEmpty &&
                  password.text.isNotEmpty &&
                  !started,
            ),
            CheckboxListTile(
              value: smsConsent,
              onChanged: busy || started
                  ? null
                  : (value) => setState(() => smsConsent = value == true),
              title: const Text(
                'Offer SMS OTP entry with Android’s one-message approval.',
              ),
            ),
            if (saved)
              action('Finish phone setup', setupPhone, enabled: !started),
            if (setupFailed)
              action('Use guided manual pairing', () async {
                widget.onManualSetup(widget.session);
              }),
            action(
              'Start bank test',
              startTest,
              enabled: saved && widget.session.connected && !started,
            ),
            if (started) ...[
              action('Return bank to test display', () async {
                final current = epoch;
                await widget.platform.call<void>('bank.return');
                await Future<void>.delayed(const Duration(seconds: 3));
                if (mounted && current == epoch) await inspect();
              }),
              action('Inspect bank screen', inspect),
              if (report?['otpToken'] is String) ...[
                Text('Bank OTP request: ${report?['otpContext'] ?? ''}'),
                TextField(
                  controller: otp,
                  obscureText: true,
                  keyboardType: TextInputType.number,
                  autocorrect: false,
                  enableSuggestions: false,
                  decoration: const InputDecoration(
                    labelText: 'OTP — never saved',
                  ),
                ),
                action('Approve bank request & provide OTP', () async {
                  final response = await api.submitOtp(
                    report!['otpToken'] as String,
                    otp.text.trim(),
                  );
                  otp.clear();
                  otpCompleted = response['entered'] == true;
                  observeSoon();
                }),
                if (smsConsent && report?['otpPayment'] == true)
                  action('Approve bank request & use SMS OTP', () async {
                    await widget.platform.call<void>('otp.listen', {
                      'token': report!['otpToken'],
                      'confirmed': true,
                    });
                  }),
                if (smsConsent)
                  action('Approve one OTP SMS', () async {
                    await widget.platform.call<void>('otp.approveSms');
                  }),
              ],
              action(
                'Fill saved login',
                fill,
                enabled: saved && report?['canFill'] == true,
              ),
              TextField(
                controller: task,
                decoration: const InputDecoration(
                  labelText: 'Test task — do not include PIN or OTP',
                ),
              ),
              action(
                'Run test task',
                () async {
                  final text = task.text.trim();
                  if (text.isEmpty || text.length > 2000) {
                    throw ArgumentError('Describe a test task');
                  }
                  if (!await ensurePlannerKey(context, widget.platform)) {
                    if (mounted) {
                      setState(
                        () => status = 'A test key is needed for automatic task planning. Login and OTP tests remain available.',
                      );
                    }
                    return;
                  }
                  if (!mounted || cancelled) return;
                  await widget.platform.call<void>('agent.run', {'task': text});
                  setState(
                    () => status =
                        'Task started. Review any bank handoff before payment.',
                  );
                },
                enabled: (report?['lines'] as List<dynamic>? ?? []).any(
                  (line) =>
                      line is String &&
                      line.startsWith('RESULT TREE_READABLE=true'),
                ),
              ),
            ],
            action('Open bank to continue manually', () async {
              await widget.platform.call<void>('bank.open');
            }),
            action('Delete saved login', () async {
              await api.delete(selected!.packageName);
              if (mounted) {
                setState(() {
                  saved = false;
                  savedHint = null;
                  report = null;
                  started = false;
                  status = 'Saved login deleted.';
                });
              }
            }),
          ],
          if (handoff != null) ...[
            const Divider(),
            Text('Your action is required: ${handoff!['reason']}'),
            action('Open bank', () async {
              await widget.platform.call<void>('bank.open');
            }),
            action('Continue observation', () async {
              await widget.platform.call<void>('agent.resume', {
                'token': handoff!['token'],
              });
              if (mounted) setState(() => handoff = null);
            }),
            action('Cancel task', () async {
              await widget.platform.call<void>('agent.cancelTask');
              if (mounted) setState(() => handoff = null);
            }),
          ],
          const Divider(),
          Text(status),
          if (busy) const LinearProgressIndicator(),
          SelectableText(
            lines.join('\n'),
            style: const TextStyle(fontFamily: 'monospace', fontSize: 12),
          ),
        ],
      ),
    );
  }

  @override
  void dispose() {
    epoch++;
    observation?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    events?.cancel();
    unawaited(flow?.dispose());
    unawaited(
      api.stop().catchError((Object error) {
        unawaited(widget.platform.log('BANK_STOP_FAILED'));
      }),
    );
    unawaited(
      widget.platform.call<void>('service.stop').catchError((Object error) {
        unawaited(widget.platform.log('BANK_SERVICE_STOP_FAILED'));
      }),
    );
    for (final controller in [login, password, search, task, otp]) {
      controller.dispose();
    }
    super.dispose();
  }
}
