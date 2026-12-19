import 'package:flutter/material.dart' hide Text;
import 'package:flutter/services.dart' show rootBundle;
import '../anim.dart';
import '../theme.dart';
import '../tr.dart';
import '../widgets.dart';
import 'termux_bridge.dart';
import 'termux_build.dart';

/// "Download Gradle resources": the same kind of popup as "Download build resources", but for the Gradle tools
/// (Java, aapt2, Gradle, the SDK license folder). They install in Termux in the background; the popup shows
/// what it is doing. After this, a Gradle build starts straight away instead of downloading in the middle.
class GradleSetup {
  static bool? _ready; // remembered for this app run once everything is confirmed

  /// True when Termux already has everything Gradle mode needs (asks Termux, so it can take a few seconds).
  static Future<bool> isReady() async {
    if (_ready == true) return true;
    if (!await TermuxBridge.channelReady() || !await TermuxBridge.installed() || !await TermuxBridge.hasPermission()) return false;
    final t = await TermuxBuild.probe();
    final ok = t != null && TermuxBuild.gradleToolsReady(t) && t['zip'] == true;
    if (ok) _ready = true;
    return ok;
  }

  /// Menu item: always opens the popup (it checks first and says "Ready" when there is nothing to download).
  static Future<void> show(BuildContext context) => showIosDialog<void>(context, (_) => const _GradleDialog());

  /// Installs the Gradle tools without a popup (the Resources card in the menu uses this).
  /// Returns null when everything is installed, or a short message when something is missing or failed.
  /// [skipIfNoTermux]: when Termux is not set up on this phone, return 'skip' instead of an error.
  static Future<String?> install({void Function(String step)? onStep, bool skipIfNoTermux = true}) async {
    try {
      if (!await TermuxBridge.channelReady() || !await TermuxBridge.installed() || !await TermuxBridge.hasPermission()) {
        return skipIfNoTermux ? 'skip' : 'Termux is not set up on this phone yet.';
      }
      if (await isReady()) return null;
      final script = await rootBundle.loadString('assets/termux/wzh_gradle_setup.sh');
      final r = TermuxRunner(
        script: script,
        onStep: onStep,
        idleTimeout: const Duration(minutes: 15),
        totalTimeout: const Duration(minutes: 60),
      );
      final o = await r.run();
      if (!o.ok) return o.message.isEmpty ? 'The download did not finish.' : o.message;
      _ready = true;
      return null;
    } catch (e) {
      return '$e'.replaceFirst('Exception: ', '');
    }
  }

  /// Before a Gradle build: installs the tools first when they are missing. Returns false if that did not work.
  static Future<bool> ensure(BuildContext context) async {
    if (_ready == true) return true;
    if (!context.mounted) return false;
    final r = await showIosDialog<bool>(context, (_) => const _GradleDialog(canHide: false));
    return r == true;
  }
}

class _GradleDialog extends StatefulWidget {
  final bool canHide;
  const _GradleDialog({this.canHide = true});
  @override
  State<_GradleDialog> createState() => _GradleDialogState();
}

class _GradleDialogState extends State<_GradleDialog> {
  String _step = 'Checking Termux';
  String? _error;
  bool _done = false;
  TermuxRunner? _runner;
  final _t0 = DateTime.now();

  @override
  void initState() {
    super.initState();
    _run();
  }

  @override
  void dispose() {
    _runner?.cancel();
    super.dispose();
  }

  Future<void> _run() async {
    setState(() {
      _error = null;
      _step = 'Checking Termux';
    });
    try {
      if (!await TermuxBridge.channelReady()) throw 'This version of the app was built without Termux support.';
      if (!await TermuxBridge.installed()) throw 'Termux is not installed. Open Set up on this phone to get it.';
      if (!await TermuxBridge.hasPermission()) throw 'This app is not allowed to run Termux commands yet. Open Set up on this phone and tap Allow.';
      if (await GradleSetup.isReady()) return _finish();
      final script = await rootBundle.loadString('assets/termux/wzh_gradle_setup.sh');
      final r = TermuxRunner(
        script: script,
        onStep: (s) {
          if (mounted) setState(() => _step = s);
        },
        idleTimeout: const Duration(minutes: 15),
        totalTimeout: const Duration(minutes: 60),
      );
      _runner = r;
      final o = await r.run();
      if (!mounted) return;
      if (!o.ok) throw o.message.isEmpty ? 'The download did not finish.' : o.message;
      GradleSetup._ready = true;
      _finish();
    } catch (e) {
      if (mounted) setState(() => _error = '$e'.replaceFirst('Exception: ', ''));
    }
  }

  Future<void> _finish() async {
    if (!mounted) return;
    setState(() => _done = true);
    await Future<void>.delayed(const Duration(milliseconds: 900));
    if (mounted) Navigator.of(context).pop(true);
  }

  String _clock() {
    final s = DateTime.now().difference(_t0).inSeconds;
    return s < 60 ? '${s}s' : '${s ~/ 60}m ${s % 60}s';
  }

  @override
  Widget build(BuildContext context) {
    const muted = Color(0xFFB4B4B8);
    if (_error != null) {
      return DialogCard(
        title: 'Gradle download failed',
        message: _error,
        actions: [
          DialogAction(widget.canHide ? 'Later' : 'Close', color: muted, onTap: () => Navigator.of(context).pop(false)),
          DialogAction('Try again', onTap: _run),
        ],
      );
    }
    if (_done) {
      return const DialogCard(title: 'Ready', message: 'Gradle resources are installed. Gradle builds on your phone are ready to use.', actions: []);
    }
    return DialogCard(
      title: 'Downloading Gradle resources',
      message: 'One-time download of Java, Gradle and the Android build tools, about 300 MB. Use Wi-Fi. It keeps going if you leave this window.',
      body: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const ClipRRect(
          borderRadius: BorderRadius.all(Radius.circular(4)),
          child: SizedBox(height: 6, child: LinearProgressIndicator(backgroundColor: Color(0x1FFFFFFF))),
        ),
        const SizedBox(height: 10),
        Text(_step, style: inter(13.5, c: C.muted)),
      ]),
      actions: widget.canHide ? [DialogAction('Hide', color: muted, onTap: () => Navigator.of(context).pop(false))] : const [],
    );
  }
}
