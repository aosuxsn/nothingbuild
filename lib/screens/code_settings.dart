import 'package:flutter/cupertino.dart' show CupertinoPageRoute;
import 'package:flutter/material.dart' hide Text;
import 'package:flutter/services.dart' show HapticFeedback;
import '../anim.dart' show IosToggle, IosScrollPhysics, Pressable, iosCurve;
import '../api.dart';
import '../theme.dart';
import '../tr.dart';
import 'code_editor.dart' show CodeProject;
import 'code_nav.dart' show gradleVariants;

/// Editor settings as one plain list: a section title, then a title and a grey line for each setting,
/// with the control on the right. Opened from the Code tab, or from the project file list inside the editor.
class EditorSettingsPage extends StatefulWidget {
  const EditorSettingsPage({super.key, this.onFullScreen});

  /// Only the editor passes this, so the Display section appears only when there is a file to show full screen.
  final VoidCallback? onFullScreen;

  static Route<void> route({VoidCallback? onFullScreen}) =>
      CupertinoPageRoute<void>(builder: (_) => EditorSettingsPage(onFullScreen: onFullScreen));

  @override
  State<EditorSettingsPage> createState() => _EditorSettingsPageState();
}

class _EditorSettingsPageState extends State<EditorSettingsPage> {
  final p = CodeProject.i;
  int _tab = 0; // 0 = the usual for the file type
  int _width = 80;
  bool _single = false;
  bool _onSave = false;
  bool _gradle = true; // on-phone builds run real Gradle instead of the fast built-in pipeline
  String _task = 'assembleDebug';

  @override
  void initState() {
    super.initState();
    p.loadPrefs();
    final pr = Api.i.prefs;
    _tab = int.tryParse(pr.getString('fmt_tab') ?? '') ?? 0;
    _tab = _tab.clamp(0, 8).toInt();
    _single = pr.getString('fmt_single') == '1';
    _width = int.tryParse(pr.getString('fmt_width') ?? '') ?? 80;
    _width = _width.clamp(40, 200).toInt();
    _onSave = pr.getString('fmt_onsave') == '1';
    _gradle = pr.getString('build_gradle') != '0'; // Gradle is the default; only an explicit Fast choice ('0') turns it off
    _task = pr.getString('build_task') ?? 'assembleDebug';
  }

  void _save() {
    final pr = Api.i.prefs;
    pr.setString('fmt_tab', '$_tab');
    pr.setString('fmt_single', _single ? '1' : '0');
    pr.setString('fmt_width', '$_width');
    pr.setString('fmt_onsave', _onSave ? '1' : '0');
  }

  Widget _head(String t) => Padding(
        padding: const EdgeInsets.fromLTRB(20, 18, 20, 4),
        child: Text(t, style: inter(13, w: FontWeight.w600, c: C.muted)),
      );

  Widget _rule() => Container(height: .5, margin: const EdgeInsets.only(top: 10), color: const Color(0x1AFFFFFF));

  Widget _label(String t, String sub) => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(t, style: inter(16)),
        const SizedBox(height: 1),
        Text(sub, style: inter(13, c: C.muted)),
      ]);

  Widget _sw(String t, String sub, bool v, void Function(bool) f) => InkWell(
        onTap: () => setState(() => f(!v)),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 11, 16, 11),
          child: Row(children: [
            Expanded(child: _label(t, sub)),
            IosToggle(value: v, onChanged: (x) => setState(() => f(x))),
          ]),
        ),
      );

  Widget _seg(String t, String sub, List<String> opts, int sel, void Function(int) f) => Padding(
        padding: const EdgeInsets.fromLTRB(20, 11, 20, 11),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _label(t, sub),
          const SizedBox(height: 10),
          Container(
            height: 36,
            decoration: BoxDecoration(color: const Color(0x1AFFFFFF), borderRadius: BorderRadius.circular(18)),
            child: Row(children: [
              for (var i = 0; i < opts.length; i++)
                Expanded(
                  child: GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: () => setState(() => f(i)),
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 220),
                      curve: iosCurve,
                      margin: const EdgeInsets.all(2),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(color: i == sel ? const Color(0xFF636366) : Colors.transparent, borderRadius: BorderRadius.circular(16)),
                      child: Text(opts[i], style: inter(13.5, w: i == sel ? FontWeight.w600 : FontWeight.w500, c: i == sel ? Colors.white : const Color(0xFF98989F))),
                    ),
                  ),
                ),
            ]),
          ),
        ]),
      );

  Widget _slide(String t, String sub, String shown, double v, double min, double max, int div, void Function(double) f) => Padding(
        padding: const EdgeInsets.fromLTRB(20, 11, 20, 11),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Expanded(child: _label(t, sub)),
            const SizedBox(width: 12),
            Text(shown, style: inter(17, w: FontWeight.w600)),
          ]),
          const SizedBox(height: 6),
          SliderTheme(
            data: SliderTheme.of(context).copyWith(
              trackHeight: 4,
              activeTrackColor: Mono.base,
              inactiveTrackColor: const Color(0xFF49494B),
              thumbColor: Colors.white,
              overlayColor: const Color(0x29F2F2F7),
              thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 10, elevation: 0, pressedElevation: 0),
              overlayShape: const RoundSliderOverlayShape(overlayRadius: 24),
              trackShape: const RoundedRectSliderTrackShape(),
              tickMarkShape: const RoundSliderTickMarkShape(tickMarkRadius: 1.5),
              activeTickMarkColor: Mono.on,
              inactiveTickMarkColor: const Color(0xFFF2F2F7).withOpacity(.4),
              valueIndicatorShape: const PaddleSliderValueIndicatorShape(),
              valueIndicatorColor: Mono.base,
              valueIndicatorTextStyle: inter(14, w: FontWeight.w600, c: Mono.on),
              showValueIndicator: ShowValueIndicator.onDrag,
            ),
            child: Slider(
              value: v,
              min: min,
              max: max,
              divisions: div,
              label: shown,
              onChanged: (x) {
                if (x != v) HapticFeedback.selectionClick();
                setState(() => f(x));
              },
              onChangeEnd: (_) => _save(),
            ),
          ),
        ]),
      );

  Widget _step(IconData i, String tip, VoidCallback f) => Semantics(
        button: true,
        label: tip,
        child: Pressable(
          onTap: f,
          scale: .88,
          child: Container(
            width: 44,
            height: 44,
            decoration: BoxDecoration(color: Mono.base, shape: BoxShape.circle),
            child: Icon(i, size: 24, color: Mono.on),
          ),
        ),
      );

  Future<void> _pickVariant() async {
    final list = gradleVariants(p.files);
    final pick = await showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      builder: (ctx) => SafeArea(
        child: ConstrainedBox(
          constraints: BoxConstraints(maxHeight: MediaQuery.of(ctx).size.height * .65),
          child: ListView(shrinkWrap: true, children: [
            Padding(padding: const EdgeInsets.fromLTRB(20, 0, 20, 2), child: Text('Gradle variant', style: inter(15, w: FontWeight.w700))),
            Padding(padding: const EdgeInsets.fromLTRB(20, 0, 20, 8), child: Text('Read from your build.gradle. Release builds come out signed with your own key.', style: inter(12.5, c: const Color(0xFF98989F)))),
            for (final v in list)
              ListTile(
                dense: true,
                leading: Icon(v.$1 == _task ? Icons.radio_button_checked_rounded : Icons.radio_button_off_rounded, size: 20, color: v.$1 == _task ? Mono.base : C.muted),
                title: Text(v.$2, style: inter(14.5)),
                subtitle: Text(v.$1, style: const TextStyle(fontFamily: 'monospace', fontSize: 11.5, color: C.muted)),
                onTap: () => Navigator.pop(ctx, v.$1),
              ),
          ]),
        ),
      ),
    );
    if (pick == null || !mounted) return;
    setState(() => _task = pick);
    Api.i.prefs.setString('build_task', pick);
  }

  void _size(double v) => setState(() => p.fontSize = v.clamp(8, 32).toDouble());

  @override
  Widget build(BuildContext context) {
    final size = p.fontSize.toStringAsFixed(p.fontSize % 1 == 0 ? 0 : 1);
    return Scaffold(
      backgroundColor: C.bg,
      body: SafeArea(
        child: Column(children: [
          SizedBox(
            height: 56,
            child: Row(children: [
              const SizedBox(width: 4),
              Semantics(
                button: true,
                label: 'Back',
                child: Pressable(
                  onTap: () => Navigator.of(context).maybePop(),
                  scale: .88,
                  child: const SizedBox(width: 48, height: 48, child: Icon(Icons.arrow_back_ios_new_rounded, size: 20, color: C.text)),
                ),
              ),
              const SizedBox(width: 4),
              Text('Settings', style: inter(20, w: FontWeight.w600)),
            ]),
          ),
          Expanded(
            child: SingleChildScrollView(
              physics: const IosScrollPhysics(),
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                _head('Editor'),
                _sw('Word wrap', 'Long lines fit the screen width.', p.wrap, (v) => p.wrap = v),
                _sw('Suggestions', 'Code completion while you type.', p.suggest, (v) => p.suggest = v),
                _sw('Auto indent', 'Enter keeps the indent of the line above.', p.autoIndent, (v) {
                  p.autoIndent = v;
                  p.savePref('ed_autoindent', v);
                }),
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 11, 12, 11),
                  child: Row(children: [
                    Expanded(
                      child: GestureDetector(
                        behavior: HitTestBehavior.opaque,
                        onTap: () => _size(13),
                        child: _label('Text size', 'Now $size. Tap to reset, or pinch the code.'),
                      ),
                    ),
                    _step(Icons.remove_rounded, 'Smaller', () => _size(p.fontSize - 1)),
                    const SizedBox(width: 8),
                    _step(Icons.add_rounded, 'Bigger', () => _size(p.fontSize + 1)),
                  ]),
                ),
                _rule(),
                _head('Formatting'),
                _sw('Format on save', 'Tidy a file when you switch tabs.', _onSave, (v) {
                  _onSave = v;
                  _save();
                }),
                _slide('Tab width', 'Spaces for each level of indent.', _tab == 0 ? 'Auto' : '$_tab', _tab.toDouble(), 0, 8, 8, (x) => _tab = x.round()),
                _sw('Single quotes', "Use ' instead of \" when formatting.", _single, (v) {
                  _single = v;
                  _save();
                }),
                _slide('Line width', 'Where long lines are wrapped.', '$_width', _width.toDouble(), 40, 200, 16, (x) => _width = x.round()),
                _rule(),
                _head('Build'),
                _seg('Build method', 'Fast is quick and fine for most apps. Gradle works like Android Studio: slower, and the first run downloads a lot.', const ['Fast', 'Gradle'], _gradle ? 1 : 0, (i) {
                  _gradle = i == 1;
                  Api.i.prefs.setString('build_gradle', _gradle ? '1' : '0');
                }),
                InkWell(
                  onTap: _gradle && p.isOpen ? _pickVariant : null,
                  child: Opacity(
                    opacity: _gradle && p.isOpen ? 1 : .4,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(20, 11, 16, 11),
                      child: Row(children: [
                        Expanded(child: _label('Gradle variant', _gradle ? (p.isOpen ? 'Debug, release or a flavor from your build.gradle.' : 'Open a project to choose one.') : 'Only used for Gradle builds.')),
                        if (_gradle) Text(_task.replaceFirst('assemble', ''), style: inter(15, c: C.muted)),
                        const SizedBox(width: 4),
                        const Icon(Icons.chevron_right_rounded, color: C.muted),
                      ]),
                    ),
                  ),
                ),
                _rule(),
                _head('Display'),
                _sw('Show line numbers', 'The number column on the left.', p.lineNumbers, (v) {
                  p.lineNumbers = v;
                  p.savePref('ed_nums', v);
                }),
                _sw('Indent guides', 'Faint lines that show each level of indent.', p.indentGuides, (v) {
                  p.indentGuides = v;
                  p.savePref('ed_guides', v);
                }),
                _sw('Show invisible characters', 'Dots for spaces and arrows for tabs.', p.showInvisibles, (v) {
                  p.showInvisibles = v;
                  p.savePref('ed_invis', v);
                }),
                if (widget.onFullScreen != null) ...[
                  InkWell(
                    onTap: () {
                      Navigator.of(context).pop();
                      widget.onFullScreen!();
                    },
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(20, 11, 16, 11),
                      child: Row(children: [
                        Expanded(child: _label('Full screen', 'Hide the bars, code only.')),
                        const Icon(Icons.chevron_right_rounded, color: C.muted),
                      ]),
                    ),
                  ),
                ],
                _rule(),
                _head('Files'),
                _sw('Restore open files', 'Reopen the files you had open when you left.', p.restoreTabs, (v) {
                  p.restoreTabs = v;
                  p.savePref('ed_restore', v);
                }),
                _sw('Hide non-text files', 'Leave images and other binary files out of the file list.', p.hideBinary, (v) {
                  p.hideBinary = v;
                  p.savePref('ed_hidebin', v);
                }),
                const SizedBox(height: 24),
              ]),
            ),
          ),
        ]),
      ),
    );
  }
}
