import 'dart:async';
import 'dart:io';
import 'package:flutter/cupertino.dart' show CupertinoPageRoute;
import 'package:flutter/material.dart' hide Text;
import 'package:flutter/services.dart' show Clipboard, ClipboardData;
import 'package:flutter/widgets.dart' as w show Text;
import '../anim.dart' show IosSpinner;
import '../quick/quick_builder.dart' show QuickBuildException;
import '../save_install.dart';
import '../termux/termux_bridge.dart' show BuildHandle;
import '../theme.dart';
import '../tr.dart';
import '../widgets.dart' show confirmLeave;
import 'code_editor.dart' show BuildErr, CodeProject, friendlyError, parseBuildErrors;

/// What the person chose in the build window, for the editor to act on.
class BuildWindowResult {
  final String action; // 'jump' (open the error in the editor) or 'full' (build on the server instead)
  final BuildErr? err;
  const BuildWindowResult(this.action, [this.err]);
}

/// The build screen of an IDE (Android Studio's "Build" tool window) for builds on this phone: what is running now
/// and how long each step took, Gradle's tasks as they go by, the live log with colours, errors you can tap to open
/// the file, a Stop button, and Install when it is done.
class BuildWindow extends StatefulWidget {
  final String appName;
  final String label; // "Gradle assembleDebug" / "Fast build"
  final Future<String> Function(void Function(String step) onStep, void Function(String chunk) onLog, BuildHandle handle) runner;

  const BuildWindow({super.key, required this.appName, required this.label, required this.runner});

  static Route<BuildWindowResult?> route({required String appName, required String label, required Future<String> Function(void Function(String), void Function(String), BuildHandle) runner}) =>
      CupertinoPageRoute<BuildWindowResult?>(builder: (_) => BuildWindow(appName: appName, label: label, runner: runner));

  @override
  State<BuildWindow> createState() => _BuildWindowState();
}

class _Step {
  final String name;
  final DateTime start;
  DateTime? end;
  _Step(this.name) : start = DateTime.now();
  Duration get took => (end ?? DateTime.now()).difference(start);
}

class _Task {
  final String name;
  final String note; // UP-TO-DATE, NO-SOURCE, FROM-CACHE, SKIPPED or ''
  final DateTime start;
  DateTime? end;
  _Task(this.name, this.note) : start = DateTime.now();
  bool get skipped => note.isNotEmpty;
}

enum _St { running, ok, failed, stopped }

class _BuildWindowState extends State<BuildWindow> {
  static const _bg = Color(0xFF121212);
  static const _line = Color(0xFF2E2E30);
  static const _maxLines = 6000;

  final lines = <String>[];
  final steps = <_Step>[];
  final tasks = <_Task>[];
  final scroll = ScrollController();
  final logScroll = ScrollController();
  var _st = _St.running;
  var _tab = 0;
  var _follow = true;
  var _warnings = 0;
  var _errorLines = 0;
  var _run = 0; // which run is current, so a stopped run's late callbacks are ignored
  var _t0 = DateTime.now();
  Duration _total = Duration.zero;
  Timer? _tick;
  String? _error;
  String? _apk;
  int? _size;
  String? _savedAt;
  List<BuildErr> _errs = const [];
  BuildHandle _handle = BuildHandle();

  @override
  void initState() {
    super.initState();
    _start();
  }

  @override
  void dispose() {
    _tick?.cancel();
    if (_st == _St.running) _handle.cancel();
    scroll.dispose();
    logScroll.dispose();
    super.dispose();
  }

  // ---------------------------------------------------------------- running

  void _start() {
    _run++;
    final me = _run;
    _handle = BuildHandle();
    lines.clear();
    steps.clear();
    tasks.clear();
    _warnings = 0;
    _errorLines = 0;
    _errs = const [];
    _error = null;
    _apk = null;
    _size = null;
    _savedAt = null;
    _st = _St.running;
    _t0 = DateTime.now();
    _total = Duration.zero;
    _follow = true;
    _tick?.cancel();
    _tick = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted && _st == _St.running) setState(() => _total = DateTime.now().difference(_t0));
    });
    _add('▸ ${widget.label}');
    setState(() {});
    _go(me);
  }

  Future<void> _go(int me) async {
    try {
      final p = await widget.runner((s) {
        if (me == _run && mounted) _onStep(s);
      }, (c) {
        if (me == _run && mounted) _onLog(c);
      }, _handle);
      if (me != _run || !mounted) return;
      int? n;
      try {
        n = await File(p).length();
      } catch (_) {}
      final pub = await FileSaver.saveToDownloads(p, widget.appName, fileName: '${FileSaver.safe(widget.appName)}.apk');
      if (me != _run || !mounted) return;
      _finish(_St.ok, apk: p, size: n, saved: pub);
      // like before: open the installer by itself (Android asks to allow "install unknown apps" if needed)
      await Future<void>.delayed(const Duration(milliseconds: 500));
      if (mounted && me == _run) FileSaver.install(p);
    } on QuickBuildException catch (e) {
      if (me != _run || !mounted) return;
      _finish(_handle.cancelled ? _St.stopped : _St.failed, error: e.message);
    } catch (_) {
      if (me != _run || !mounted) return;
      _finish(_handle.cancelled ? _St.stopped : _St.failed, error: 'Something broke while building. Try again, or build on the server instead.');
    }
  }

  void _onStep(String s) {
    if (steps.isNotEmpty && steps.last.name == s) return;
    steps.lastOrNull?.end = DateTime.now();
    steps.add(_Step(s));
    _add('› $s');
    setState(() {});
  }

  void _onLog(String chunk) {
    for (final l in chunk.split('\n')) {
      final t = l.trimRight();
      if (t.isEmpty && lines.isNotEmpty && lines.last.isEmpty) continue;
      final m = RegExp(r'^> Task (\S+)(?:\s+(UP-TO-DATE|NO-SOURCE|FROM-CACHE|SKIPPED))?').firstMatch(t);
      if (m != null) {
        tasks.lastOrNull?.end = DateTime.now();
        tasks.add(_Task(m.group(1)!, m.group(2) ?? ''));
      }
      if (RegExp(r'^\s*w: |warning:', caseSensitive: false).hasMatch(t)) _warnings++;
      if (RegExp(r'^\s*e: |error:|FAILED$|Exception').hasMatch(t)) _errorLines++;
      _add(t);
    }
    setState(() {});
  }

  void _add(String l) {
    lines.add(l);
    if (lines.length > _maxLines) lines.removeRange(0, lines.length - _maxLines);
    if (_follow) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        final c = _tab == 0 ? scroll : logScroll;
        if (c.hasClients && _follow) c.jumpTo(c.position.maxScrollExtent);
      });
    }
  }

  void _finish(_St st, {String? apk, int? size, String? saved, String? error}) {
    _tick?.cancel();
    final now = DateTime.now();
    steps.lastOrNull?.end ??= now;
    tasks.lastOrNull?.end ??= now;
    _total = now.difference(_t0);
    _errs = st == _St.ok ? const [] : parseBuildErrors(lines, max: 30);
    // so the editor's Problems panel and Build output tab have it too
    final p = CodeProject.i;
    p.lastLog = lines.length > 600 ? lines.sublist(lines.length - 600) : List<String>.of(lines);
    p.lastErrors = _errs;
    p.lastBuildNote = switch (st) {
      _St.ok => 'Build finished',
      _St.stopped => 'Build cancelled',
      _ => _errs.isEmpty ? 'Build failed' : 'Build failed · ${_errs.length} ${_errs.length == 1 ? 'error' : 'errors'} in your files',
    };
    _add(switch (st) {
      _St.ok => 'BUILD SUCCESSFUL in ${_dur(_total)}',
      _St.stopped => 'BUILD STOPPED after ${_dur(_total)}',
      _ => 'BUILD FAILED in ${_dur(_total)}${error == null ? '' : '\n$error'}',
    });
    setState(() {
      _st = st;
      _apk = apk;
      _size = size;
      _savedAt = saved;
      _error = error;
    });
  }

  void _stop() {
    _handle.cancel();
  }

  Future<void> _back() async {
    if (_st == _St.running) {
      final leave = await confirmLeave(context, title: 'Stop the build?', message: 'Going back stops this build.', stay: 'Keep building', leave: 'Stop and go back');
      if (!leave || !mounted) return;
      _stop();
    }
    if (mounted) Navigator.of(context).pop();
  }

  // ---------------------------------------------------------------- pieces

  String _dur(Duration d) {
    final s = d.inSeconds;
    if (s < 60) return d.inMilliseconds < 10000 && s < 10 ? '${(d.inMilliseconds / 1000).toStringAsFixed(1)}s' : '${s}s';
    return '${s ~/ 60}m ${s % 60}s';
  }

  String _mb(int b) => b >= 1048576 ? '${(b / 1048576).toStringAsFixed(1)} MB' : '${(b / 1024).round()} KB';

  Color get _stColor => switch (_st) {
        _St.running => C.teal,
        _St.ok => C.teal,
        _St.failed => C.red,
        _St.stopped => const Color(0xFFE5C07B),
      };

  Widget _icon(_St st, {double size = 18}) => switch (st) {
        _St.running => SizedBox(width: size, height: size, child: IosSpinner(size: size - 2)),
        _St.ok => Icon(Icons.check_circle_rounded, size: size, color: C.teal),
        _St.failed => Icon(Icons.error_rounded, size: size, color: C.red),
        _St.stopped => Icon(Icons.stop_circle_rounded, size: size, color: const Color(0xFFE5C07B)),
      };

  Widget _header() {
    final title = switch (_st) {
      _St.running => 'Building…',
      _St.ok => 'Build successful',
      _St.failed => 'Build failed',
      _St.stopped => 'Build stopped',
    };
    final sub = [
      widget.label,
      if (_errorLines > 0 || _errs.isNotEmpty) '${_errs.isNotEmpty ? _errs.length : _errorLines} ${(_errs.isNotEmpty ? _errs.length : _errorLines) == 1 ? 'error' : 'errors'}',
      if (_warnings > 0) '$_warnings ${_warnings == 1 ? 'warning' : 'warnings'}',
    ].join('  ·  ');
    return Container(
      padding: const EdgeInsets.fromLTRB(4, 6, 14, 8),
      child: Row(children: [
        IconButton(onPressed: _back, icon: const Icon(Icons.chevron_left_rounded, size: 28, color: C.text)),
        _icon(_st, size: 22),
        const SizedBox(width: 10),
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text(title, style: inter(16, w: FontWeight.w700, c: _st == _St.failed ? C.red : C.text)),
            Text(sub, maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(12, c: C.muted)),
          ]),
        ),
        Text(_dur(_total), style: TextStyle(fontFamily: 'monospace', fontSize: 14, fontWeight: FontWeight.w600, color: _stColor)),
      ]),
    );
  }

  Widget _progress() => SizedBox(
        height: 3,
        child: _st == _St.running
            ? LinearProgressIndicator(backgroundColor: _line, color: C.teal, minHeight: 3)
            : Container(color: _stColor),
      );

  Widget _tabs() {
    Widget t(String name, int i, [String? badge]) {
      final on = _tab == i;
      return GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () => setState(() => _tab = i),
        child: Container(
          height: 40,
          padding: const EdgeInsets.symmetric(horizontal: 14),
          alignment: Alignment.center,
          decoration: BoxDecoration(border: Border(bottom: BorderSide(color: on ? C.teal : Colors.transparent, width: 2))),
          child: Text(badge == null ? name : '$name  $badge', style: inter(13.5, w: on ? FontWeight.w700 : FontWeight.w400, c: on ? C.text : C.muted)),
        ),
      );
    }

    return Container(
      decoration: const BoxDecoration(border: Border(bottom: BorderSide(color: _line))),
      child: Row(children: [
        const SizedBox(width: 6),
        t('Build', 0),
        t('Log', 1, lines.isEmpty ? null : '${lines.length}'),
        const Spacer(),
        IconButton(
          tooltip: 'Copy the log',
          onPressed: () {
            Clipboard.setData(ClipboardData(text: lines.join('\n')));
            ScaffoldMessenger.maybeOf(context)?.showSnackBar(const SnackBar(content: w.Text('Log copied'), duration: Duration(seconds: 1)));
          },
          icon: const Icon(Icons.copy_rounded, size: 19, color: C.muted),
        ),
      ]),
    );
  }

  /// A row of the tree.
  Widget _row({required Widget lead, required String text, String? right, int indent = 0, Color? color, VoidCallback? onTap, String? sub, bool mono = false}) {
    return InkWell(
      onTap: onTap,
      child: Padding(
        padding: EdgeInsets.fromLTRB(14.0 + indent * 20, 6, 14, 6),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          SizedBox(width: 20, height: 20, child: Center(child: lead)),
          const SizedBox(width: 10),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              w.Text(text, maxLines: 3, overflow: TextOverflow.ellipsis, style: mono ? TextStyle(fontFamily: 'monospace', fontSize: 12.5, color: color ?? C.text) : inter(14, c: color ?? C.text)),
              if (sub != null) Padding(padding: const EdgeInsets.only(top: 2), child: Text(sub, maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(11.5, c: C.muted))),
            ]),
          ),
          if (right != null) Padding(padding: const EdgeInsets.only(left: 8, top: 2), child: Text(right, style: TextStyle(fontFamily: 'monospace', fontSize: 12, color: C.muted))),
        ]),
      ),
    );
  }

  Widget _tree() {
    final out = <Widget>[];
    out.add(_row(
      lead: _icon(_st, size: 18),
      text: 'Build ${widget.appName}',
      right: _dur(_total),
      color: _st == _St.failed ? C.red : null,
    ));
    for (var i = 0; i < steps.length; i++) {
      final s = steps[i];
      final last = i == steps.length - 1;
      final running = last && _st == _St.running;
      final failed = last && _st == _St.failed;
      out.add(_row(
        indent: 1,
        lead: running ? SizedBox(width: 14, height: 14, child: IosSpinner(size: 13)) : Icon(failed ? Icons.cancel_rounded : Icons.check_rounded, size: 16, color: failed ? C.red : C.teal),
        text: s.name,
        right: _dur(s.took),
        color: running ? C.text : (failed ? C.red : C.muted),
      ));
    }
    if (tasks.isNotEmpty) {
      final done = tasks.where((t) => !t.skipped).length;
      out.add(Padding(
        padding: const EdgeInsets.fromLTRB(14, 12, 14, 2),
        child: Text('GRADLE TASKS  ·  ${tasks.length} total, ${tasks.length - done} up to date or skipped', style: inter(11.5, w: FontWeight.w700, c: C.muted)),
      ));
      // the tail is what matters while it runs; keep the tree light on long builds
      final shown = tasks.length > 120 ? tasks.sublist(tasks.length - 120) : tasks;
      for (var i = 0; i < shown.length; i++) {
        final t = shown[i];
        final running = _st == _St.running && identical(t, tasks.last);
        out.add(_row(
          indent: 1,
          lead: running ? SizedBox(width: 12, height: 12, child: IosSpinner(size: 11)) : Icon(t.skipped ? Icons.remove_rounded : Icons.check_rounded, size: 15, color: t.skipped ? C.muted : C.teal),
          text: t.name,
          mono: true,
          color: t.skipped ? C.muted : C.text,
          right: t.skipped ? t.note.toLowerCase().replaceAll('-', ' ') : (t.end == null && !running ? null : _dur((t.end ?? DateTime.now()).difference(t.start))),
        ));
      }
    }
    if (_st != _St.running && _st != _St.ok) {
      if (_errs.isNotEmpty) {
        out.add(Padding(
          padding: const EdgeInsets.fromLTRB(14, 14, 14, 2),
          child: Text('ERRORS IN YOUR FILES  ·  ${_errs.length}', style: inter(11.5, w: FontWeight.w700, c: C.red)),
        ));
        for (final e in _errs) {
          out.add(_row(
            indent: 1,
            lead: const Icon(Icons.error_outline_rounded, size: 17, color: C.red),
            text: e.msg.isEmpty ? 'Build error' : e.msg,
            sub: '${e.file}:${e.line}${e.col == null ? '' : ':${e.col}'}',
            onTap: () => Navigator.of(context).pop(BuildWindowResult('jump', e)),
          ));
        }
      }
      final why = friendlyError(lines.join('\n'));
      final text = why ?? _error;
      if (text != null && text.isNotEmpty) {
        out.add(Container(
          margin: const EdgeInsets.fromLTRB(14, 14, 14, 4),
          padding: const EdgeInsets.all(12),
          decoration: BoxDecoration(color: C.card, borderRadius: BorderRadius.circular(12)),
          child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Icon(Icons.lightbulb_outline_rounded, size: 18, color: Color(0xFFE5C07B)),
            const SizedBox(width: 10),
            Expanded(child: Text(text, style: inter(13, c: C.text, h: 1.35))),
          ]),
        ));
      }
    }
    if (_st == _St.ok && _apk != null) {
      out.add(Container(
        margin: const EdgeInsets.fromLTRB(14, 14, 14, 4),
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(color: C.card, borderRadius: BorderRadius.circular(12)),
        child: Row(children: [
          Icon(Icons.android_rounded, size: 26, color: C.teal),
          const SizedBox(width: 12),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text('${widget.appName}.apk${_size == null ? '' : '  ·  ${_mb(_size!)}'}', style: inter(14, w: FontWeight.w600)),
              Text(_savedAt == null ? 'Ready to install' : 'Saved to $_savedAt', maxLines: 2, overflow: TextOverflow.ellipsis, style: inter(12, c: C.muted)),
            ]),
          ),
        ]),
      ));
    }
    return NotificationListener<ScrollNotification>(
      onNotification: (n) {
        if (n is UserScrollNotification || n is ScrollUpdateNotification) {
          final atEnd = n.metrics.pixels >= n.metrics.maxScrollExtent - 40;
          if (atEnd != _follow) setState(() => _follow = atEnd);
        }
        return false;
      },
      child: ListView(controller: scroll, padding: const EdgeInsets.only(top: 6, bottom: 16), children: out),
    );
  }

  Color _lineColor(String l) {
    if (l.startsWith('BUILD FAILED') || RegExp(r'^\s*e: |error:|FAILURE|Exception|FAILED').hasMatch(l)) return const Color(0xFFFF8A82);
    if (l.startsWith('BUILD SUCCESSFUL')) return C.teal;
    if (RegExp(r'^\s*w: |warning', caseSensitive: false).hasMatch(l)) return const Color(0xFFE5C07B);
    if (l.startsWith('›') || l.startsWith('▸')) return const Color(0xFF9CDCFE);
    if (l.startsWith('> Task')) return const Color(0xFF7FB7A8);
    return const Color(0xFFC8C8CC);
  }

  Widget _log() {
    return Stack(children: [
      NotificationListener<ScrollNotification>(
        onNotification: (n) {
          if (n is UserScrollNotification || n is ScrollUpdateNotification) {
            final atEnd = n.metrics.pixels >= n.metrics.maxScrollExtent - 40;
            if (atEnd != _follow) setState(() => _follow = atEnd);
          }
          return false;
        },
        child: Scrollbar(
          controller: logScroll,
          child: ListView.builder(
            controller: logScroll,
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 16),
            itemCount: lines.length,
            itemBuilder: (_, i) {
              final l = lines[i];
              final hit = RegExp(r'\.(kt|java|xml|gradle|kts|dart):\d+|\(\d+, \d+\)').hasMatch(l);
              return GestureDetector(
                onTap: hit
                    ? () {
                        final e = parseBuildErrors([l], max: 1);
                        if (e.isNotEmpty) Navigator.of(context).pop(BuildWindowResult('jump', e.first));
                      }
                    : null,
                child: w.Text(l.isEmpty ? ' ' : l, style: TextStyle(fontFamily: 'monospace', fontSize: 11.5, height: 1.4, color: _lineColor(l), decoration: hit ? TextDecoration.underline : null, decorationColor: const Color(0x66FFFFFF))),
              );
            },
          ),
        ),
      ),
      if (!_follow && _st == _St.running)
        Positioned(
          right: 14,
          bottom: 14,
          child: FloatingActionButton.small(
            heroTag: null,
            backgroundColor: C.card,
            onPressed: () {
              setState(() => _follow = true);
              if (logScroll.hasClients) logScroll.jumpTo(logScroll.position.maxScrollExtent);
            },
            child: const Icon(Icons.keyboard_double_arrow_down_rounded, color: C.text),
          ),
        ),
    ]);
  }

  Widget _btn(String t, VoidCallback f, {bool primary = false, IconData? icon, Color? color}) => Expanded(
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4),
          child: SizedBox(
            height: 46,
            child: primary
                ? FilledButton.icon(
                    onPressed: f,
                    style: FilledButton.styleFrom(backgroundColor: C.tealBtn, foregroundColor: C.onTeal, shape: const StadiumBorder()),
                    icon: icon == null ? const SizedBox.shrink() : Icon(icon, size: 19),
                    label: Text(t, style: inter(14.5, w: FontWeight.w700, c: C.onTeal)),
                  )
                : OutlinedButton.icon(
                    onPressed: f,
                    style: OutlinedButton.styleFrom(side: BorderSide(color: color ?? _line), shape: const StadiumBorder()),
                    icon: icon == null ? const SizedBox.shrink() : Icon(icon, size: 19, color: color ?? C.text),
                    label: Text(t, style: inter(14.5, w: FontWeight.w600, c: color ?? C.text)),
                  ),
          ),
        ),
      );

  Widget _actions() {
    final first = _errs.isEmpty ? null : _errs.first;
    final List<Widget> row;
    switch (_st) {
      case _St.running:
        row = [_btn('Stop', _stop, icon: Icons.stop_rounded, color: C.red)];
      case _St.ok:
        row = [
          _btn('Back to editor', () => Navigator.of(context).pop(), icon: Icons.code_rounded),
          if (_apk != null) _btn('Install', () => FileSaver.install(_apk!), primary: true, icon: Icons.install_mobile_rounded),
        ];
      case _St.failed:
      case _St.stopped:
        row = [
          _btn('Run again', _start, icon: Icons.refresh_rounded),
          if (first != null) _btn('Fix first error', () => Navigator.of(context).pop(BuildWindowResult('jump', first)), primary: true, icon: Icons.my_location_rounded) else _btn('Back to editor', () => Navigator.of(context).pop(), primary: true, icon: Icons.code_rounded),
        ];
    }
    return Container(
      decoration: const BoxDecoration(color: _bg, border: Border(top: BorderSide(color: _line))),
      padding: const EdgeInsets.fromLTRB(10, 10, 10, 10),
      child: SafeArea(
        top: false,
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          Row(children: row),
          if (_st == _St.failed || _st == _St.stopped)
            TextButton(
              onPressed: () => Navigator.of(context).pop(const BuildWindowResult('full')),
              child: Text('Build on the server instead', style: inter(13.5, c: C.muted)),
            ),
        ]),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: _st != _St.running,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _back();
      },
      child: Scaffold(
        backgroundColor: _bg,
        body: SafeArea(
          bottom: false,
          child: Column(children: [
            _header(),
            _progress(),
            _tabs(),
            Expanded(child: _tab == 0 ? _tree() : _log()),
            _actions(),
          ]),
        ),
      ),
    );
  }
}
