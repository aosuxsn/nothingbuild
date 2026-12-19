import 'dart:math' as math;
import 'package:flutter/material.dart' hide Text;
import '../anim.dart';
import '../api.dart';
import '../theme.dart';
import '../tr.dart';

const _kTourKey = 'wzhTourSeen';

bool tourSeen() => Api.i.prefs.getString(_kTourKey) == '1';

/// The intro slides. Shown once on first launch and from Settings > Take the tour.
Future<void> showTour(BuildContext context) {
  Api.i.prefs.setString(_kTourKey, '1');
  return Navigator.of(context, rootNavigator: true).push(PageRouteBuilder<void>(
    opaque: true,
    transitionDuration: const Duration(milliseconds: 340),
    reverseTransitionDuration: const Duration(milliseconds: 240),
    pageBuilder: (c, a, s) => const _Tour(),
    transitionsBuilder: (c, a, s, child) => FadeTransition(opacity: CurvedAnimation(parent: a, curve: Curves.easeOut), child: child),
  ));
}

class _Tour extends StatefulWidget {
  const _Tour();
  @override
  State<_Tour> createState() => _TourState();
}

class _TourState extends State<_Tour> with SingleTickerProviderStateMixin {
  // kind: 0 add, 1 check, 2 tabs, 3 build done (animated check)
  static const _slides = [
    (0, 'Add your app', 'Choose an HTML file or a ZIP project, or paste a website link. Pick what you have.'),
    (1, 'We check it first', 'Before you build, a quick check spots common problems, like a missing file or a wrong folder, so you don’t waste a build.'),
    (2, 'More in the tabs', 'Edit code in Code, publish apps in Store, put sites online in Host, and share APKs with a link in Share.'),
    (3, 'Build and download', 'Pick Full or Quick build, watch the progress, then download your APK. Finished builds stay in Recent builds.'),
  ];
  final _pc = PageController();
  late final AnimationController _loop = AnimationController(vsync: this, duration: const Duration(milliseconds: 3600))..repeat();
  int _cur = 0;

  @override
  void dispose() {
    _pc.dispose();
    _loop.dispose();
    super.dispose();
  }

  void _next() {
    if (_cur == _slides.length - 1) {
      Navigator.of(context).pop();
    } else {
      _pc.nextPage(duration: const Duration(milliseconds: 340), curve: iosCurve);
    }
  }

  double get _page => (_pc.hasClients && _pc.position.haveDimensions) ? (_pc.page ?? _cur.toDouble()) : _cur.toDouble();

  @override
  Widget build(BuildContext context) {
    final last = _cur == _slides.length - 1;
    return Scaffold(
      backgroundColor: C.bg,
      body: SafeArea(
        child: Column(children: [
          Expanded(
            child: PageView.builder(
              controller: _pc,
              itemCount: _slides.length,
              physics: const IosScrollPhysics(),
              onPageChanged: (i) => setState(() => _cur = i),
              itemBuilder: (c, i) => AnimatedBuilder(
                animation: _pc,
                builder: (c, _) {
                  // d: -1 .. 1, how far this page is from centre. The picture drifts faster than the text.
                  final d = (i - _page).clamp(-1.0, 1.0);
                  final w = MediaQuery.of(context).size.width;
                  final fade = (1 - d.abs() * 1.4).clamp(0.0, 1.0);
                  return Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 30),
                    child: Column(children: [
                      Expanded(
                        flex: 11,
                        child: Transform.translate(
                          offset: Offset(d * w * .45, 0),
                          child: Opacity(
                            opacity: fade,
                            child: Center(child: _Art(kind: _slides[i].$1, loop: _loop)),
                          ),
                        ),
                      ),
                      Expanded(
                        flex: 6,
                        child: Opacity(
                          opacity: fade,
                          child: Column(mainAxisAlignment: MainAxisAlignment.start, children: [
                            Text(_slides[i].$2, textAlign: TextAlign.center, style: inter(28, w: FontWeight.w700, h: 1.15)),
                            const SizedBox(height: 14),
                            Text(_slides[i].$3, textAlign: TextAlign.center, style: inter(17, c: C.muted, h: 1.45)),
                          ]),
                        ),
                      ),
                    ]),
                  );
                },
              ),
            ),
          ),
          Row(mainAxisAlignment: MainAxisAlignment.center, children: [
            for (var i = 0; i < _slides.length; i++)
              Pressable(
                scale: .8,
                onTap: () => _pc.animateToPage(i, duration: const Duration(milliseconds: 300), curve: iosCurve),
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 210),
                  curve: iosCurve,
                  margin: const EdgeInsets.symmetric(horizontal: 3),
                  width: i == _cur ? 22 : 8, height: 8,
                  decoration: BoxDecoration(color: i == _cur ? C.teal : const Color(0xFF3A3A3C), borderRadius: BorderRadius.circular(4)),
                ),
              ),
          ]),
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 26, 20, 24),
            child: Pressable(
              onTap: _next,
              child: Container(
                height: 54, alignment: Alignment.center,
                decoration: BoxDecoration(color: C.tealBtn, borderRadius: BorderRadius.circular(999)),
                child: AnimatedSwitcher(
                  duration: const Duration(milliseconds: 180),
                  child: Text(last ? 'Get started' : 'Next', key: ValueKey(last), style: inter(18, w: FontWeight.w700, c: C.onTeal)),
                ),
              ),
            ),
          ),
        ]),
      ),
    );
  }
}

/// The picture on each slide, drawn in the app's own colours (phone frame, cards, accent).
class _Art extends StatelessWidget {
  final int kind;
  final Animation<double> loop;
  const _Art({required this.kind, required this.loop});

  @override
  Widget build(BuildContext context) {
    if (kind == 3) return _CheckBurst(loop: loop);
    return AspectRatio(
      aspectRatio: .62,
      child: LayoutBuilder(builder: (c, box) {
        final h = box.maxHeight.isFinite ? box.maxHeight : 300.0;
        final ph = math.min(h, 330.0);
        return Center(
          child: SizedBox(
            width: ph * .56, height: ph,
            child: AnimatedBuilder(
              animation: loop,
              builder: (c, _) => CustomPaint(painter: _PhonePainter(kind, loop.value, C.teal)),
            ),
          ),
        );
      }),
    );
  }
}

class _PhonePainter extends CustomPainter {
  final int kind;
  final double t;
  final Color accent;
  _PhonePainter(this.kind, this.t, this.accent);

  @override
  void paint(Canvas canvas, Size s) {
    final w = s.width, h = s.height;
    final frame = RRect.fromRectAndRadius(Rect.fromLTWH(0, 0, w, h), Radius.circular(w * .16));
    canvas.drawRRect(frame, Paint()..color = C.card);
    canvas.drawRRect(frame, Paint()..style = PaintingStyle.stroke..strokeWidth = 3..color = const Color(0xFF3A3A3C));
    // notch
    canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromCenter(center: Offset(w / 2, h * .035), width: w * .3, height: h * .018), Radius.circular(6)), Paint()..color = const Color(0xFF3A3A3C));
    final line = Paint()..color = const Color(0xFF2C2C2F);
    final pad = w * .1;
    // pulse 0..1 loop
    final pulse = (math.sin(t * 2 * math.pi) + 1) / 2;
    if (kind == 0) {
      // file picker: dashed drop box with an upload arrow, file rows below
      final box = RRect.fromRectAndRadius(Rect.fromLTWH(pad, h * .1, w - pad * 2, h * .36), Radius.circular(14));
      canvas.drawRRect(box, Paint()..color = accent.withOpacity(.08 + .06 * pulse));
      _dashed(canvas, box, Paint()..style = PaintingStyle.stroke..strokeWidth = 2..color = accent.withOpacity(.7));
      final c = box.center.translate(0, -math.sin(t * 2 * math.pi) * 4);
      final a = Paint()..color = accent..style = PaintingStyle.stroke..strokeWidth = 4..strokeCap = StrokeCap.round..strokeJoin = StrokeJoin.round;
      canvas.drawLine(c.translate(0, 16), c.translate(0, -16), a);
      canvas.drawPath(Path()..moveTo(c.dx - 12, c.dy - 4)..lineTo(c.dx, c.dy - 16)..lineTo(c.dx + 12, c.dy - 4), a);
      for (var i = 0; i < 3; i++) {
        final y = h * .52 + i * h * .1;
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad, y, w - pad * 2, h * .075), Radius.circular(10)), line);
        canvas.drawCircle(Offset(pad + 14, y + h * .0375), 6, Paint()..color = i == 0 ? accent : const Color(0xFF3A3A3C));
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad + 30, y + h * .028, w * (.34 - i * .05), 5), Radius.circular(3)), Paint()..color = const Color(0xFF4A4A4D));
      }
    } else if (kind == 1) {
      // checklist: rows tick one after another
      for (var i = 0; i < 4; i++) {
        final y = h * .12 + i * h * .105;
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad, y, w - pad * 2, h * .08), Radius.circular(10)), line);
        final done = ((t * 5) - i).clamp(0.0, 1.0);
        final cc = Offset(pad + 18, y + h * .04);
        canvas.drawCircle(cc, 9, Paint()..color = Color.lerp(const Color(0xFF3A3A3C), accent, done)!);
        if (done > 0) {
          final p = Path()..moveTo(cc.dx - 4, cc.dy)..lineTo(cc.dx - 1, cc.dy + 3.5)..lineTo(cc.dx + 5, cc.dy - 3.5);
          canvas.drawPath(p, Paint()..style = PaintingStyle.stroke..strokeWidth = 2.2..strokeCap = StrokeCap.round..color = C.onTeal.withOpacity(done));
        }
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad + 38, y + h * .031, w * (.42 - (i % 2) * .08), 5), Radius.circular(3)), Paint()..color = const Color(0xFF4A4A4D));
      }
      final scan = (t * 1.0) % 1.0;
      canvas.drawRect(Rect.fromLTWH(pad, h * .1 + scan * h * .45, w - pad * 2, 2), Paint()..color = accent.withOpacity(.5));
    } else {
      // tabs: four tiles (Code, Store, Host, Share) and a bottom bar
      final names = [Icons.code_rounded, Icons.storefront_outlined, Icons.public_rounded, Icons.share_outlined];
      final tw = (w - pad * 2 - 12) / 2, th = h * .2;
      for (var i = 0; i < 4; i++) {
        final x = pad + (i % 2) * (tw + 12), y = h * .1 + (i ~/ 2) * (th + 12);
        final on = ((t * 4).floor() % 4) == i;
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(x, y, tw, th), Radius.circular(14)), Paint()..color = on ? accent.withOpacity(.18) : const Color(0xFF2C2C2F));
        _icon(canvas, names[i], Offset(x + tw / 2, y + th / 2), w * .16, on ? accent : const Color(0xFF8F8F94));
      }
      final by = h * .62;
      for (var i = 0; i < 3; i++) {
        canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad, by + i * h * .075, w * (.8 - i * .15), 6), Radius.circular(3)), Paint()..color = const Color(0xFF3A3A3C));
      }
      canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(pad, h * .9, w - pad * 2, h * .05), Radius.circular(12)), line);
    }
  }

  void _icon(Canvas canvas, IconData icon, Offset c, double size, Color color) {
    final tp = TextPainter(
      text: TextSpan(text: String.fromCharCode(icon.codePoint), style: TextStyle(fontSize: size, fontFamily: icon.fontFamily, package: icon.fontPackage, color: color)),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(canvas, c - Offset(tp.width / 2, tp.height / 2));
  }

  void _dashed(Canvas canvas, RRect r, Paint p) {
    final path = Path()..addRRect(r);
    for (final m in path.computeMetrics()) {
      var d = 0.0;
      while (d < m.length) {
        canvas.drawPath(m.extractPath(d, math.min(d + 9, m.length)), p);
        d += 16;
      }
    }
  }

  @override
  bool shouldRepaint(_PhonePainter o) => o.t != t || o.kind != kind || o.accent != accent;
}

/// Last slide: a soft glow grows, turns into a solid circle, the tick draws itself and small dots burst out,
/// then a "Build complete" label fades in. Loops, like the sample video.
class _CheckBurst extends StatelessWidget {
  final Animation<double> loop;
  const _CheckBurst({required this.loop});
  @override
  Widget build(BuildContext context) => SizedBox(
        width: 240, height: 240,
        child: AnimatedBuilder(
          animation: loop,
          builder: (c, _) => CustomPaint(painter: _BurstPainter(loop.value, C.teal, C.onTeal)),
        ),
      );
}

class _BurstPainter extends CustomPainter {
  final double t;
  final Color accent, on;
  _BurstPainter(this.t, this.accent, this.on);

  double _s(double a, double b, [Curve c = Curves.easeOutCubic]) => c.transform(((t - a) / (b - a)).clamp(0.0, 1.0));

  @override
  void paint(Canvas canvas, Size s) {
    final c = s.center(Offset.zero);
    final out = 1 - _s(.86, .98, Curves.easeIn); // everything fades near the end of the loop
    // 1) soft glow grows (0 .. .22)
    final glow = _s(0, .22);
    if (t < .30) {
      canvas.drawCircle(c, 46 * glow, Paint()
        ..color = accent.withOpacity(.55 * (1 - _s(.22, .30)))
        ..maskFilter = MaskFilter.blur(BlurStyle.normal, 14));
    }
    // 2) solid circle pops in with a small overshoot (.22 .. .42)
    final pop = _s(.22, .46, Curves.elasticOut);
    final r = 40 * pop;
    if (r > 0) {
      canvas.drawCircle(c, r + 10 * pop, Paint()..color = accent.withOpacity(.18 * out));
      canvas.drawCircle(c, r, Paint()..color = accent.withOpacity(out));
      // 3) tick draws itself (.30 .. .52)
      final tick = _s(.30, .52);
      final path = Path()..moveTo(c.dx - 17, c.dy + 1)..lineTo(c.dx - 5, c.dy + 13)..lineTo(c.dx + 18, c.dy - 12);
      final m = path.computeMetrics().first;
      canvas.drawPath(m.extractPath(0, m.length * tick), Paint()
        ..style = PaintingStyle.stroke..strokeWidth = 7..strokeCap = StrokeCap.round..strokeJoin = StrokeJoin.round
        ..color = on.withOpacity(out));
    }
    // 4) dots burst outward (.36 .. .75)
    final b = _s(.36, .75);
    if (b > 0) {
      for (var i = 0; i < 12; i++) {
        final ang = i / 12 * 2 * math.pi + (i.isEven ? 0 : .12);
        final dist = 56 + (i % 3) * 14 + 40 * b;
        final sz = (i % 3 == 0 ? 5.0 : 3.2) * (1 - b * .5);
        final col = i % 4 == 0 ? Color.lerp(accent, Colors.white, .55)! : accent;
        canvas.drawCircle(c + Offset(math.cos(ang), math.sin(ang)) * dist, sz, Paint()..color = col.withOpacity((1 - b) * out));
      }
    }
    // 5) label
    final lab = _s(.50, .64) * out;
    if (lab > 0) {
      final tp = TextPainter(
        text: TextSpan(text: 'Build complete', style: inter(15, w: FontWeight.w600, c: accent.withOpacity(lab))),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(c.dx - tp.width / 2, c.dy + 72 + (1 - lab) * 8));
    }
  }

  @override
  bool shouldRepaint(_BurstPainter o) => o.t != t || o.accent != accent;
}
