import 'package:flutter/foundation.dart' show defaultTargetPlatform, TargetPlatform;
import 'package:flutter/material.dart';
import 'accent.dart';
import 'package:flutter/cupertino.dart' show CupertinoPageTransitionsBuilder;

/// Colors measured from the real app's screenshots (dark theme).
class C {
  static const bg = Color(0xFF121214);
  static const card = Color(0xFF1C1C1E);
  static const sheet = Color(0xFF262628);
  static const field = Color(0xFF262628);
  static const line = Color(0xFF28282A);
  static Color get teal => Accent.i.base;
  static Color get tealBtn => Accent.i.base;
  static Color get tealDeep => Accent.i.deep;
  static Color get tealDim => Accent.i.dim;
  /// Selected-card surfaces: neutral dark grey with a faint touch of the chosen theme color (never fixed green).
  static Color get tint => Color.lerp(const Color(0xFF262628), Accent.i.base, .07)!;
  static Color get tintHi => Color.lerp(const Color(0xFF2A2A2C), Accent.i.base, .09)!;
  static Color get tintLo => Color.lerp(const Color(0xFF222224), Accent.i.base, .05)!;
  static Color get onTeal => Accent.i.on;
  static const muted = Color(0xFF8F8F94);
  static const red = Color(0xFFF0483E);
  static const text = Color(0xFFE7EAEF);
}

/// The code screens' accent. It follows the theme color picked in Appearance (Neutral is the default, which looks
/// the same as before: light ink on the dark surfaces, dark text on top of it).
class Mono {
  static Color get base => Accent.i.base;
  static Color get on => Accent.i.on;
  /// A soft filled background (selected chips, toggles): the accent mixed far into the dark surface.
  static Color get deep => Color.lerp(const Color(0xFF111111), Accent.i.base, .12)!;
}

/// One place that sets the type scale: slightly smaller than the raw sizes, with Apple's own
/// San Francisco tracking per size so text looks like iOS.
const _typeScale = .92;

/// On iPhone the real system font (San Francisco) is used. Android can't legally ship SF, so there
/// it uses Inter (the closest match, drawn after SF) with SF's exact tracking and line height.
bool get _isIos => defaultTargetPlatform == TargetPlatform.iOS;

/// SF Pro tracking in logical px by point size (Apple's published values, interpolated).
double _sfTracking(double size) {
  final t = <double, double>{
    10: .12, 11: .06, 12: 0, 13: -.08, 14: -.15, 15: -.24, 16: -.32, 17: -.41,
    18: -.43, 20: -.45, 22: -.26, 24: -.2, 28: .36, 34: .38,
  };
  final ks = t.keys.toList();
  if (size <= ks.first) return t[ks.first]!;
  if (size >= ks.last) return t[ks.last]!;
  for (var i = 1; i < ks.length; i++) {
    if (size <= ks[i]) {
      final a = ks[i - 1], b = ks[i];
      return t[a]! + (t[b]! - t[a]!) * ((size - a) / (b - a));
    }
  }
  return 0;
}

final Map<int, TextStyle> _styleCache = {};
TextStyle inter(double size, {FontWeight w = FontWeight.w400, Color c = C.text, double? h}) {
  // Built once per distinct style and reused: looking the font up on every rebuild is slow on weak phones.
  final key = Object.hash(size, w.index, c.value, h);
  return _styleCache[key] ??= _build(size, w, c, h);
}

TextStyle _build(double size, FontWeight w, Color c, double? h) {
  // Source Sans 3 runs a little smaller than Inter at the same point size, so it is scaled up a touch.
  final fs = (size * _typeScale * 1.07 * 2).round() / 2;
  // Bundled in the app (assets/fonts), so the text never changes to another font while a download is pending.
  // Inter fills in letters Source Sans does not have.
  return TextStyle(
    fontFamily: 'SourceSans3',
    fontFamilyFallback: const ['Inter'],
    fontSize: fs, fontWeight: w, color: c, height: h ?? 1.28, letterSpacing: 0,
  );
}

/// Screen and section titles: the same iOS-style font as everything else, just heavier and tighter.
TextStyle heading(double size, {FontWeight w = FontWeight.w700, Color c = C.text, double? h}) => inter(size, w: w, c: c, h: h ?? 1.15);

ThemeData buildTheme() => ThemeData.dark().copyWith(
      useMaterial3: true,
      scaffoldBackgroundColor: C.bg,
      colorScheme: ColorScheme.dark(primary: C.teal, onPrimary: C.onTeal, secondary: C.teal, surface: C.card, onSurface: C.text),
      splashFactory: NoSplash.splashFactory,
      pageTransitionsTheme: const PageTransitionsTheme(builders: {
        TargetPlatform.android: CupertinoPageTransitionsBuilder(),
        TargetPlatform.iOS: CupertinoPageTransitionsBuilder(),
      }),
      highlightColor: Colors.transparent,
      textTheme: ThemeData.dark().textTheme.apply(fontFamily: 'SourceSans3'),
      // Material 3 structure with iOS 27 touches: hairline dividers, big rounded sheets, floating pill snackbars.
      dividerTheme: const DividerThemeData(color: Color(0x1AFFFFFF), thickness: .5, space: .5),
      bottomSheetTheme: const BottomSheetThemeData(
        backgroundColor: C.card,
        surfaceTintColor: Colors.transparent,
        showDragHandle: true,
        dragHandleColor: Color(0x33FFFFFF),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(28))),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: const Color(0xFF2C2C2E),
        contentTextStyle: inter(14, c: C.text),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
      ),
      sliderTheme: SliderThemeData(
        trackHeight: 4,
        activeTrackColor: C.teal,
        inactiveTrackColor: const Color(0xFF49494B),
        thumbColor: Colors.white,
        overlayColor: C.teal.withOpacity(.16),
        thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 10, elevation: 0, pressedElevation: 0),
        trackShape: const RoundedRectSliderTrackShape(),
      ),
      // Switch: mint track, white thumb. Off: grey track, white thumb.
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.all(Colors.white),
        trackColor: WidgetStateProperty.resolveWith((s) => s.contains(WidgetState.selected) ? C.teal : const Color(0xFF49494B)),
        trackOutlineColor: WidgetStateProperty.all(Colors.transparent),
      ),
      // Round mint check with a dark tick.
      checkboxTheme: CheckboxThemeData(
        shape: const CircleBorder(),
        fillColor: WidgetStateProperty.resolveWith((s) => s.contains(WidgetState.selected) ? C.teal : Colors.transparent),
        checkColor: WidgetStateProperty.all(C.onTeal),
        side: const BorderSide(color: Color(0xFF8F8F94), width: 1.6),
      ),
      // Round mint button with a dark plus.
      floatingActionButtonTheme: FloatingActionButtonThemeData(
        backgroundColor: C.teal,
        foregroundColor: C.onTeal,
        elevation: 0, focusElevation: 0, hoverElevation: 0, highlightElevation: 0,
        shape: const CircleBorder(),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
          backgroundColor: C.teal, foregroundColor: C.onTeal,
          shape: const StadiumBorder(), minimumSize: const Size(64, 50),
          textStyle: inter(16, w: FontWeight.w600),
        ),
      ),
      // Tonal button: pale lavender pill with dark text (the "Export" look).
      elevatedButtonTheme: ElevatedButtonThemeData(
        style: ElevatedButton.styleFrom(
          backgroundColor: const Color(0xFFD8DCFF), foregroundColor: const Color(0xFF121214),
          elevation: 0, shape: const StadiumBorder(), minimumSize: const Size(64, 50),
          textStyle: inter(16, w: FontWeight.w600),
        ),
      ),
      // Search / text fields: soft grey pill, no outline.
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: C.field,
        hintStyle: inter(18, c: C.muted),
        contentPadding: const EdgeInsets.symmetric(horizontal: 24, vertical: 16),
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: BorderSide.none),
        enabledBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: BorderSide.none),
        focusedBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: BorderSide(color: C.teal, width: 1.2)),
      ),
      // Pill nav bar: grey capsule with a light outline, selected item in a lighter pill, mint label.
      navigationBarTheme: NavigationBarThemeData(
        backgroundColor: const Color(0xFF232325),
        indicatorColor: const Color(0xFF3E3E40),
        indicatorShape: const StadiumBorder(),
        surfaceTintColor: Colors.transparent,
        labelTextStyle: WidgetStateProperty.resolveWith((s) =>
            inter(14, w: FontWeight.w600, c: s.contains(WidgetState.selected) ? C.teal : Colors.white)),
      ),
      progressIndicatorTheme: ProgressIndicatorThemeData(color: C.teal, linearTrackColor: const Color(0x1FFFFFFF)),
      textSelectionTheme: TextSelectionThemeData(cursorColor: C.teal, selectionColor: C.teal.withOpacity(.3), selectionHandleColor: C.teal),
    );
