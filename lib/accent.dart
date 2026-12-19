import 'package:flutter/material.dart';
import 'api.dart';

/// Theme color: six rows, five shades each (same hue per row, only saturation and brightness change).
/// The last row is Neutral (light to dark grey), which is the default.
const kAccentHues = <String>['Teal', 'Blue', 'Purple', 'Coral', 'Pink', 'Neutral'];
const kAccentShades = <List<Color>>[
  [Color(0xFFADF8DE), Color(0xFF68F3C1), Color(0xFF14ECA3), Color(0xFF0FB57D), Color(0xFF0A8058)], // mint: the middle one is the exact bright green
  [Color(0xFF8CC4F5), Color(0xFF5AA9EE), Color(0xFF2F8FE6), Color(0xFF1F70BF), Color(0xFF17558F)],
  [Color(0xFFC3A8F0), Color(0xFFA883E6), Color(0xFF8C5FDB), Color(0xFF6F46B8), Color(0xFF54348F)],
  [Color(0xFFF5B5A6), Color(0xFFF29683), Color(0xFFEE765F), Color(0xFFCC5A45), Color(0xFFA04434)],
  [Color(0xFFF4A9C4), Color(0xFFEE84AB), Color(0xFFE4608F), Color(0xFFBC4A73), Color(0xFF903758)],
  [Color(0xFFF2F2F7), Color(0xFFD1D1D6), Color(0xFFAEAEB2), Color(0xFF8E8E93), Color(0xFF636366)],
];

/// The app's one accent color. Everything that used to be a fixed teal reads from here.
class Accent {
  Accent._();
  static final Accent i = Accent._();
  static const _defaultIndex = 2; // Teal row, mint 14ECA3 (01FFA9 with 15% less saturation) (matches the reference look)

  /// row * 5 + column
  final ValueNotifier<int> index = ValueNotifier(_defaultIndex);

  Color get base => kAccentShades[index.value ~/ 5][index.value % 5];

  /// Text and icons that sit on a filled accent button: dark on light shades, white on deep ones.
  Color get on => base.computeLuminance() > .3 ? const Color(0xFF252527) : Colors.white;

  Color get deep => Color.lerp(const Color(0xFF111111), base, .26)!;
  Color get dim => Color.lerp(const Color(0xFF111111), base, .62)!;

  /// Reads the saved choice. Call after Api.i.init().
  void load() {
    final v = int.tryParse(Api.i.prefs.getString('accent_v3') ?? '');
    if (v != null && v >= 0 && v < kAccentShades.length * 5) index.value = v;
  }

  Future<void> set(int v) async {
    if (v < 0 || v >= kAccentShades.length * 5 || v == index.value) return;
    index.value = v;
    _repaintAll();
    await Api.i.prefs.setString('accent_v3', '$v');
  }

  /// The accent is read when each widget is built, so every widget is told to build again.
  /// Their state is kept (same as hot reload).
  void _repaintAll() {
    void visit(Element e) {
      e.markNeedsBuild();
      e.visitChildren(visit);
    }

    WidgetsBinding.instance.rootElement?.visitChildren(visit);
  }
}
