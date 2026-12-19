import 'package:flutter/material.dart';
import 'package:flutter/cupertino.dart' show RefreshIndicatorMode;
import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/foundation.dart' show ValueListenable;
import 'package:flutter/physics.dart' show SpringDescription, SpringSimulation;
import 'package:flutter/services.dart' show HapticFeedback;
import 'theme.dart';

/// The curve iOS uses for sheets, drawers and page pushes.
const iosCurve = Cubic(.32, .72, 0, 1);

/// Springs defined the way iOS defines them: a response (seconds) and a damping ratio.
/// smooth 1.0 (no overshoot), snappy 0.85 (tiny overshoot), bouncy 0.70 (visible overshoot).
class IosSpring {
  static SpringDescription of(double response, double ratio) {
    final w = 2 * math.pi / response; // natural frequency
    return SpringDescription(mass: 1, stiffness: w * w, damping: 2 * ratio * w);
  }

  static SpringDescription smooth([double response = .45]) => of(response, 1.0);
  static SpringDescription snappy([double response = .35]) => of(response, .85);
  static SpringDescription bouncy([double response = .50]) => of(response, .70);
}

/// A route curve that follows a real spring (0 -> 1), so sheets and drawers settle like iOS.
/// [seconds] is how long the spring takes to settle; use it as the route's duration.
class SpringCurve extends Curve {
  final SpringDescription spring;
  final double seconds;
  final SpringSimulation _sim;
  SpringCurve._(this.spring, this.seconds) : _sim = SpringSimulation(spring, 0, 1, 0);

  factory SpringCurve(SpringDescription spring) {
    final sim = SpringSimulation(spring, 0, 1, 0);
    var t = 0.0;
    var settled = 0.0;
    while (t < 3) {
      t += 1 / 120;
      if ((sim.x(t) - 1).abs() > .004) settled = t;
    }
    return SpringCurve._(spring, math.max(settled + 1 / 120, .2));
  }

  Duration get duration => Duration(milliseconds: (seconds * 1000).ceil());

  @override
  double transformInternal(double t) => _sim.x(t * seconds);
}

/// Shared spring curves (built once; each one also says how long it takes to settle).
final sheetSpring = SpringCurve(IosSpring.smooth(.34));
final drawerSpring = SpringCurve(IosSpring.smooth(.34));
final popSpring = SpringCurve(IosSpring.snappy(.30));
final dialogSpring = SpringCurve(IosSpring.snappy(.34));

/// UIKit rubber band: offset = (1 - 1 / ((c * x / d) + 1)) * d, with c = 0.55 and d the size of
/// the scroll view. [x] is how far the finger has pulled past the edge.
double rubberBand(double x, double d, {double c = .55}) {
  if (x <= 0 || d <= 0) return 0;
  return (1 - 1 / ((c * x / d) + 1)) * d;
}

/// Inverse of [rubberBand]: how far the finger had to pull to get [o] of stretch.
double _rubberBandInverse(double o, double d, {double c = .55}) {
  if (o <= 0) return 0;
  final r = (o / d).clamp(0.0, .999);
  return o / (c * (1 - r));
}

/// Scroll physics with the exact UIKit rubber band while dragging past an edge, and a
/// critically damped spring (no overshoot) bringing it back. Fling velocity is kept.
class IosScrollPhysics extends BouncingScrollPhysics {
  const IosScrollPhysics({super.parent});

  @override
  IosScrollPhysics applyTo(ScrollPhysics? ancestor) => IosScrollPhysics(parent: buildParent(ancestor));

  @override
  SpringDescription get spring => IosSpring.smooth(.45);

  @override
  double applyPhysicsToUserOffset(ScrollMetrics position, double offset) {
    if (offset == 0) return 0;
    final d = position.viewportDimension;
    final dir = offset.sign;
    final amount = offset.abs();
    final pastStart = math.max(position.minScrollExtent - position.pixels, 0.0);
    final pastEnd = math.max(position.pixels - position.maxScrollExtent, 0.0);
    final over = math.max(pastStart, pastEnd);

    if (over > 0) {
      // offset > 0 moves pixels down (towards the start edge); < 0 towards the end edge.
      final easing = (pastStart > 0 && offset < 0) || (pastEnd > 0 && offset > 0);
      final pulled = _rubberBandInverse(over, d);
      if (easing) {
        if (amount >= pulled) return dir * (over + (amount - pulled)); // back inside: normal scroll
        return dir * (over - rubberBand(pulled - amount, d));
      }
      return dir * (rubberBand(pulled + amount, d) - over);
    }

    // Inside the content: the part of this move that crosses an edge is rubber-banded.
    final next = position.pixels - offset;
    if (next < position.minScrollExtent) {
      final inside = position.pixels - position.minScrollExtent;
      return dir * (inside + rubberBand(amount - inside, d));
    }
    if (next > position.maxScrollExtent) {
      final inside = position.maxScrollExtent - position.pixels;
      return dir * (inside + rubberBand(amount - inside, d));
    }
    return offset;
  }
}

/// iOS-style press feedback: dips fast under the finger, then springs back with a tiny
/// overshoot. A very quick tap still shows the full dip, (no vibration).
class Pressable extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final double scale;
  final bool haptic;

  /// iOS 26 / 27 "liquid" feel: while the finger is held and moves, a small control stretches toward it
  /// and springs back with a little wobble when let go. Large cards (over ~96 px) never stretch.
  final bool liquid;
  const Pressable({super.key, required this.child, this.onTap, this.scale = .97, this.haptic = true, this.liquid = true});
  @override
  State<Pressable> createState() => _PressableState();
}

class _PressableState extends State<Pressable> with TickerProviderStateMixin {
  late final AnimationController _c = AnimationController.unbounded(vsync: this, value: 1);
  late final AnimationController _cx = AnimationController.unbounded(vsync: this, value: 0);
  late final AnimationController _cy = AnimationController.unbounded(vsync: this, value: 0);
  DateTime _downAt = DateTime.fromMillisecondsSinceEpoch(0);
  bool _held = false;
  Offset _origin = Offset.zero;
  Size _size = Size.zero;
  bool _stretchy = false;

  static final _press = IosSpring.smooth(.18);
  static final _release = IosSpring.snappy(.30);
  static final _wobble = IosSpring.bouncy(.42);

  void _to(double v, SpringDescription d) =>
      _c.animateWith(SpringSimulation(d, _c.value, v, _c.velocity));

  void _down(TapDownDetails d) {
    _held = true;
    _downAt = DateTime.now();
    _origin = d.globalPosition;
    final box = context.findRenderObject();
    _size = box is RenderBox && box.hasSize ? box.size : Size.zero;
    _stretchy = widget.liquid && _size != Size.zero && _size.shortestSide <= 96;
    _cx.stop();
    _cy.stop();
    _to(widget.scale, _press);
  }

  void _move(PointerMoveEvent e) {
    if (!_held || !_stretchy) return;
    final dx = e.position.dx - _origin.dx, dy = e.position.dy - _origin.dy;
    // The same rubber band as scrolling, so the stretch gets heavier the further the finger goes.
    _cx.value = dx.sign * rubberBand(dx.abs(), 16);
    _cy.value = dy.sign * rubberBand(dy.abs(), 16);
  }

  void _up() {
    if (!_held) return;
    _held = false;
    if (_cx.value != 0 || _cy.value != 0) {
      _cx.animateWith(SpringSimulation(_wobble, _cx.value, 0, _cx.velocity));
      _cy.animateWith(SpringSimulation(_wobble, _cy.value, 0, _cy.velocity));
    }
    // Let the dip be seen even on a very quick tap.
    final wait = 70 - DateTime.now().difference(_downAt).inMilliseconds;
    if (wait > 0) {
      Future.delayed(Duration(milliseconds: wait), () { if (mounted && !_held) _to(1, _release); });
    } else {
      _to(1, _release);
    }
  }

  @override
  void dispose() {
    _c.dispose();
    _cx.dispose();
    _cy.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onTap != null;
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerMove: enabled ? _move : null,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: enabled ? _down : null,
        onTapUp: enabled ? (_) => _up() : null,
        onTapCancel: enabled ? _up : null,
        onTap: enabled
            ? () {
                widget.onTap!();
              }
            : null,
        child: AnimatedBuilder(
          animation: Listenable.merge([_c, _cx, _cy]),
          // Its own layer: the pressed widget is drawn once and only scaled while the spring runs.
          child: RepaintBoundary(child: widget.child),
          builder: (context, child) {
            final v = _c.value;
            // scale 1 means "no dip": dividing by zero here would turn the opacity into NaN.
            final span = 1 - widget.scale;
            final dip = span <= 0 ? 0.0 : ((1 - v) / span).clamp(0.0, 1.0);
            final ox = _cx.value, oy = _cy.value;
            Widget w = Transform.scale(scale: v, child: child);
            if ((ox != 0 || oy != 0) && _size != Size.zero) {
              // Volume-preserving: longer along the pull, a little thinner across it. It stays pinned on the
              // side away from the finger, so the near edge is the one that moves.
              final ax = ox.abs() / _size.width * .9, ay = oy.abs() / _size.height * .9;
              final sx = 1 + ax - ay * .5, sy = 1 + ay - ax * .5;
              w = Transform(
                alignment: Alignment(-ox.sign, -oy.sign),
                transform: Matrix4.diagonal3Values(sx, sy, 1),
                child: w,
              );
            }
            return Opacity(opacity: 1 - .12 * dip, child: w);
          },
        ),
      ),
    );
  }
}

/// iOS toggle: the thumb is a snappy spring, can be dragged, and keeps the finger's velocity
/// when let go.
class IosToggle extends StatefulWidget {
  final bool value;
  final ValueChanged<bool> onChanged;
  const IosToggle({super.key, required this.value, required this.onChanged});
  @override
  State<IosToggle> createState() => _IosToggleState();
}

class _IosToggleState extends State<IosToggle> with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController.unbounded(vsync: this, value: widget.value ? 1 : 0);
  static final _spring = IosSpring.snappy(.30);
  static const _travel = 20.0; // px the thumb moves between off and on (51 wide - 2*2 padding - 27 thumb = 20)
  bool _dragging = false;

  void _to(double target, double velocity) =>
      _c.animateWith(SpringSimulation(_spring, _c.value, target, velocity));

  @override
  void didUpdateWidget(IosToggle old) {
    super.didUpdateWidget(old);
    if (!_dragging && old.value != widget.value) _to(widget.value ? 1 : 0, _c.velocity);
  }

  void _dragUpdate(DragUpdateDetails d) {
    _dragging = true;
    _c.stop();
    _c.value = (_c.value + d.delta.dx / _travel).clamp(-.1, 1.1).toDouble();
  }

  void _dragEnd(DragEndDetails d) {
    _dragging = false;
    final v = d.velocity.pixelsPerSecond.dx / _travel;
    final on = _c.value + v * .12 > .5;
    _to(on ? 1 : 0, v);
    if (on != widget.value) widget.onChanged(on);
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Pressable(
        scale: .92,
        haptic: false,
        onTap: () => widget.onChanged(!widget.value),
        child: GestureDetector(
          onHorizontalDragUpdate: _dragUpdate,
          onHorizontalDragEnd: _dragEnd,
          onHorizontalDragCancel: () => _dragging = false,
          child: AnimatedBuilder(
            animation: _c,
            builder: (context, _) {
              final v = _c.value;
              final t = v.clamp(0.0, 1.0).toDouble();
              return Container(
                width: 51, height: 31,
                padding: const EdgeInsets.all(2),
                decoration: BoxDecoration(
                  // Neutral switch: soft grey when off, near-white when on. The thumb goes from white to dark so it always shows.
                  color: Color.lerp(const Color(0xFF49494B), C.teal, t),
                  borderRadius: BorderRadius.circular(15.5)),
                child: Align(
                  alignment: Alignment.centerLeft,
                  child: Transform.translate(
                    offset: Offset(_travel * v, 0),
                    child: Container(
                      width: 27, height: 27,
                      decoration: BoxDecoration(
                        color: Colors.white,
                        shape: BoxShape.circle,
                        boxShadow: [
                          BoxShadow(color: Color.lerp(const Color(0x26000000), const Color(0x00000000), t)!, blurRadius: 8, offset: const Offset(0, 3)),
                          BoxShadow(color: Color.lerp(const Color(0x1F000000), const Color(0x00000000), t)!, blurRadius: 1, offset: const Offset(0, 1)),
                        ]),
                    ),
                  ),
                ),
              );
            },
          ),
        ),
      );
}

Future<T?> showIosSheet<T>(BuildContext context, WidgetBuilder builder) {
  // Set by the drag handler when a flick closes the sheet: from then on the sheet's own spring
  // (which carries the finger's velocity) moves it, and the route only fades the backdrop.
  final flung = ValueNotifier<bool>(false);
  final origin = LastTap.fresh();
  return Navigator.of(context, rootNavigator: true).push(PageRouteBuilder<T>(
    opaque: false,
    barrierDismissible: true,
    barrierLabel: 'close',
    barrierColor: Colors.black.withOpacity(.62),
    transitionDuration: sheetSpring.duration,
    reverseTransitionDuration: const Duration(milliseconds: 300),
    pageBuilder: (c, a, s) => Material(
        type: MaterialType.transparency,
        child: Align(
            alignment: Alignment.bottomCenter,
            child: _SheetDrag(flung: flung, child: _DropReveal(animation: a, origin: origin, bypass: flung, child: builder(c))))),
  ));
}

Future<T?> showIosDrawer<T>(BuildContext context, WidgetBuilder builder) =>
    Navigator.of(context, rootNavigator: true).push(PageRouteBuilder<T>(
      opaque: false,
      barrierDismissible: true,
      barrierLabel: 'close',
      barrierColor: Colors.black.withOpacity(.55),
      transitionDuration: glassSpring.duration,
      reverseTransitionDuration: const Duration(milliseconds: 290),
      pageBuilder: (c, a, s) => Material(type: MaterialType.transparency, child: Align(alignment: Alignment.centerLeft, child: builder(c))),
      transitionsBuilder: glassTransition(fallback: Alignment.centerLeft),
    ));

Future<T?> showIosDialog<T>(BuildContext context, WidgetBuilder builder, {bool dismissible = false}) =>
    Navigator.of(context, rootNavigator: true).push(PageRouteBuilder<T>(
      opaque: false,
      barrierDismissible: dismissible,
      barrierLabel: dismissible ? 'Dismiss' : null,
      barrierColor: Colors.black.withOpacity(.5),
      transitionDuration: glassSpring.duration,
      reverseTransitionDuration: const Duration(milliseconds: 180),
      pageBuilder: (c, a, s) => Material(type: MaterialType.transparency, child: Center(child: builder(c))),
      transitionsBuilder: glassTransition(fallback: Alignment.center, frost: true),
    ));

/// The app's one loader -- the "web to app" mark. An outline keeps morphing between a circle (the web) and an
/// app-icon squircle (the app) while a comet runs around it and a "W" is drawn and wiped inside. White by default
/// so it reads on every background; pass [color] to tint it. (Class name kept so every existing spinner in the app
/// picks up the new look.)
class IosSpinner extends StatefulWidget {
  final double size;
  final Color? color;
  const IosSpinner({super.key, this.size = 24, this.color});
  @override
  State<IosSpinner> createState() => _IosSpinnerState();
}

class _IosSpinnerState extends State<IosSpinner> with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(vsync: this, duration: const Duration(milliseconds: 1600))..repeat();

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => SizedBox(
        width: widget.size,
        height: widget.size,
        child: RepaintBoundary(child: CustomPaint(painter: _MarkPainter(loop: _c, color: widget.color ?? Colors.white))),
      );
}

/// Paints the mark. Two modes share one painter so the pull-to-refresh hands over to the spinner without a jump:
///  * [loop] set: circle <-> squircle morph, a comet round the outline, the W drawn and wiped (spinning/refreshing).
///  * [loop] null: as [assemble] goes 0 -> 1 (pulling) the outline draws itself, turns, the W is written, and the
///    circle becomes the squircle -- so a full pull ends exactly where the loop starts.
class _MarkPainter extends CustomPainter {
  final Animation<double>? loop;
  final double assemble;
  final Color color;
  _MarkPainter({this.loop, this.assemble = 1, required this.color}) : super(repaint: loop);

  /// Superellipse |x/a|^n + |y/a|^n = 1 starting at the top, clockwise. n = 2 is a circle, n ~ 5 an app-icon squircle.
  static Path _shape(double a, double n) {
    final p = Path();
    const steps = 72;
    final e = 2 / n;
    for (var i = 0; i <= steps; i++) {
      final th = 2 * math.pi * i / steps;
      final sn = math.sin(th), cs = math.cos(th);
      final x = a * sn.sign * math.pow(sn.abs(), e).toDouble();
      final y = -a * cs.sign * math.pow(cs.abs(), e).toDouble();
      if (i == 0) {
        p.moveTo(x, y);
      } else {
        p.lineTo(x, y);
      }
    }
    p.close();
    return p;
  }

  /// Draws the part of [m] from distance d0 to d1, wrapping past the end of the outline.
  static void _seg(Canvas c, ui.PathMetric m, double d0, double d1, Paint paint) {
    final len = m.length;
    final span = d1 - d0;
    if (span <= 0) return;
    final s0 = d0 % len;
    if (s0 + span <= len) {
      c.drawPath(m.extractPath(s0, s0 + span), paint);
    } else {
      c.drawPath(m.extractPath(s0, len), paint);
      c.drawPath(m.extractPath(0, s0 + span - len), paint);
    }
  }

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.shortestSide;
    final sw = math.max(1.6, s * .085);
    final a = s / 2 * .86 - sw / 2;
    final looping = loop != null;
    final k = loop?.value ?? 0.0;
    final p = assemble.clamp(0.0, 1.0);
    final fly = Curves.easeOutCubic.transform(p);

    double n, scale = 1, rot = 0;
    if (looping) {
      n = 5 - 3 * (.5 - .5 * math.cos(2 * math.pi * k)); // squircle -> circle -> squircle
    } else {
      n = 2 + 3 * Curves.easeInOut.transform(((p - .55) / .45).clamp(0.0, 1.0));
      scale = .55 + .45 * fly;
      rot = -(1 - fly) * math.pi;
    }

    canvas.save();
    canvas.translate(size.width / 2, size.height / 2);
    canvas.rotate(rot);
    canvas.scale(scale);

    final shape = _shape(a, n);
    final m = shape.computeMetrics().first;
    final len = m.length;
    final line = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = sw
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..isAntiAlias = true;

    final fade = looping ? 1.0 : fly;
    line.color = color.withOpacity(.2 * fade);
    canvas.drawPath(shape, line);

    if (looping) {
      // the comet: a tapering tail that fades out behind a bright head
      final head = k * len, tail = len * .38;
      const segs = 32;
      line.strokeCap = StrokeCap.butt;
      for (var i = 0; i < segs; i++) {
        final f1 = (i + 1) / segs;
        line.strokeWidth = sw * (.55 + .45 * f1);
        line.color = color.withOpacity(math.pow(f1, 1.6).toDouble());
        _seg(canvas, m, head - tail * (1 - i / segs), head - tail * (1 - f1), line);
      }
      final t = m.getTangentForOffset(head % len);
      if (t != null) canvas.drawCircle(t.position, sw * .5, Paint()..color = color..isAntiAlias = true);
    } else {
      line.color = color;
      if (p > .001) canvas.drawPath(m.extractPath(0, len * p), line);
    }

    // the W (the app's monogram), drawn and wiped; too small to read below ~22px, so a pulsing dot there
    if (s >= 22) {
      final w = a * .5;
      const pts = [Offset(-1, -.55), Offset(-.5, .6), Offset(0, -.15), Offset(.5, .6), Offset(1, -.55)];
      final wp = Path()..moveTo(pts[0].dx * w, pts[0].dy * w);
      for (var i = 1; i < pts.length; i++) {
        wp.lineTo(pts[i].dx * w, pts[i].dy * w);
      }
      final wm = wp.computeMetrics().first;
      double from, to;
      if (looping) {
        final kw = (k + .5) % 1.0; // starts fully written, so it picks up where a pull ended
        from = Curves.easeInOut.transform(((kw - .5) * 2).clamp(0.0, 1.0));
        to = Curves.easeInOut.transform((kw * 2).clamp(0.0, 1.0));
      } else {
        from = 0;
        to = Curves.easeOut.transform(p);
      }
      if (to - from > .04) {
        final wl = Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = sw * .9
          ..strokeCap = StrokeCap.round
          ..strokeJoin = StrokeJoin.round
          ..isAntiAlias = true
          ..color = color.withOpacity(fade);
        canvas.drawPath(wm.extractPath(wm.length * from, wm.length * to), wl);
      }
    } else {
      final pulse = looping ? .55 + .45 * math.sin(2 * math.pi * k) : p;
      canvas.drawCircle(Offset.zero, sw * .65, Paint()..color = color.withOpacity(pulse.clamp(0.0, 1.0))..isAntiAlias = true);
    }
    canvas.restore();
  }

  @override
  bool shouldRepaint(_MarkPainter old) => old.color != color || old.assemble != assemble || old.loop != loop;
}

/// A progress bar in the same family as [IosSpinner]: a row of rounded dashes instead of a flat
/// bar. value == null plays the same travelling wave as the spinner/pull-to-refresh (indeterminate);
/// a real value lights dashes up to that point, with a soft shimmer riding the lit edge.
class DotProgressBar extends StatefulWidget {
  final double? value;
  final Color color, backgroundColor;
  final double minHeight;
  const DotProgressBar({super.key, required this.value, required this.color, required this.backgroundColor, this.minHeight = 6});
  @override
  State<DotProgressBar> createState() => _DotProgressBarState();
}

class _DotProgressBarState extends State<DotProgressBar> with SingleTickerProviderStateMixin {
  late final _c = AnimationController(vsync: this, duration: const Duration(milliseconds: 1500))..repeat();
  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LayoutBuilder(
        builder: (context, box) => RepaintBoundary(
          child: CustomPaint(
            size: Size(box.maxWidth.isFinite ? box.maxWidth : 200, widget.minHeight),
            painter: _DotBarPainter(_c, widget.value, widget.color, widget.backgroundColor),
          ),
        ),
      );
}

class _DotBarPainter extends CustomPainter {
  final Animation<double> t;
  final double? value;
  final Color color, bg;
  _DotBarPainter(this.t, this.value, this.color, this.bg) : super(repaint: t);

  @override
  void paint(Canvas canvas, Size size) {
    final h = size.height;
    final dashW = h * 1.6, gap = h * .9;
    final n = (size.width / (dashW + gap)).floor().clamp(6, 200);
    final totalW = n * dashW + (n - 1) * gap;
    final startX = (size.width - totalW) / 2;
    final r = Radius.circular(h / 2);
    final paint = Paint()..isAntiAlias = true;
    final k = t.value;
    final v = value;
    final lit = v == null ? 0.0 : v.clamp(0.0, 1.0) * n;
    for (var i = 0; i < n; i++) {
      Color c;
      if (v == null) {
        // the same travelling wave as the ring spinner, but in a straight line
        final ph = ((i / n) - k) % 1.0;
        final f = (1 - (ph < 0 ? ph + 1 : ph) * 2.2).clamp(0.0, 1.0);
        c = Color.lerp(bg, color, f)!;
      } else {
        final f = (lit - i).clamp(0.0, 1.0);
        c = Color.lerp(bg, color, f)!;
        if (f > .99) {
          // a soft shimmer rides along the lit portion only
          final ph = ((i / n) - k) % 1.0;
          final glow = (1 - (ph < 0 ? ph + 1 : ph)).clamp(0.0, 1.0);
          c = Color.lerp(c, Colors.white, glow * .25)!;
        }
      }
      paint.color = c;
      canvas.drawRRect(RRect.fromRectAndRadius(Rect.fromLTWH(startX + i * (dashW + gap), 0, dashW, h), r), paint);
    }
  }

  @override
  bool shouldRepaint(_DotBarPainter old) => true;
}

/// The ring counterpart of [DotProgressBar], for a circular percentage (the mini download button
/// on a store listing). Same travelling wave when value is null, dots fill in around the ring
/// as value grows otherwise -- the determinate sibling of [IosSpinner]'s ring of dots.
class DotProgressRing extends StatefulWidget {
  final double? value;
  final double size;
  final Color color, backgroundColor;
  const DotProgressRing({super.key, required this.value, this.size = 28, required this.color, required this.backgroundColor});
  @override
  State<DotProgressRing> createState() => _DotProgressRingState();
}

class _DotProgressRingState extends State<DotProgressRing> with SingleTickerProviderStateMixin {
  late final _c = AnimationController(vsync: this, duration: const Duration(milliseconds: 1600))..repeat();
  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => SizedBox(
        width: widget.size,
        height: widget.size,
        child: RepaintBoundary(child: CustomPaint(painter: _DotRingProgressPainter(_c, widget.value, widget.color, widget.backgroundColor))),
      );
}

class _DotRingProgressPainter extends CustomPainter {
  final Animation<double> t;
  final double? value;
  final Color color, bg;
  _DotRingProgressPainter(this.t, this.value, this.color, this.bg) : super(repaint: t);

  @override
  void paint(Canvas canvas, Size size) {
    const n = 12;
    final k = t.value;
    final c = size.center(Offset.zero);
    final half = size.shortestSide / 2;
    final ringR = half * .72;
    final v = value;
    final lit = v == null ? 0.0 : v.clamp(0.0, 1.0) * n;
    final paint = Paint()..isAntiAlias = true;
    for (var i = 0; i < n; i++) {
      final a = 2 * math.pi * i / n - math.pi / 2;
      double f;
      if (v == null) {
        final ph = ((i / n) - k) % 1.0;
        f = (1 - (ph < 0 ? ph + 1 : ph) * 2.2).clamp(0.0, 1.0);
      } else {
        f = (lit - i).clamp(0.0, 1.0);
      }
      var col = Color.lerp(bg, color, f)!;
      if (v != null && f > .99) {
        final ph = ((i / n) - k) % 1.0;
        final glow = (1 - (ph < 0 ? ph + 1 : ph)).clamp(0.0, 1.0);
        col = Color.lerp(col, Colors.white, glow * .3)!;
      }
      paint.color = col;
      canvas.drawCircle(c + Offset(math.cos(a), math.sin(a)) * ringR, half * (f > .99 ? .11 : .085), paint);
    }
  }

  @override
  bool shouldRepaint(_DotRingProgressPainter old) => true;
}

/// The pull-to-refresh indicator: the app's own mark. As you pull, the outline draws itself and turns, the W is
/// written inside and the circle firms up into the app-icon squircle; past the trigger distance it is complete
/// and you feel a tick; let go and the comet starts circling while it refreshes, then it shrinks away. Pass to
/// CupertinoSliverRefreshControl(builder: ...).
Widget dotRefreshBuilder(BuildContext context, RefreshIndicatorMode mode, double pulled, double trigger, double extent) =>
    _MarkPull(mode: mode, pulled: pulled, trigger: trigger, extent: extent);

class _MarkPull extends StatefulWidget {
  final RefreshIndicatorMode mode;
  final double pulled, trigger, extent;
  const _MarkPull({required this.mode, required this.pulled, required this.trigger, required this.extent});
  @override
  State<_MarkPull> createState() => _MarkPullState();
}

class _MarkPullState extends State<_MarkPull> with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(vsync: this, duration: const Duration(milliseconds: 1600));

  bool get _spinning => widget.mode == RefreshIndicatorMode.refresh || widget.mode == RefreshIndicatorMode.done;

  @override
  void initState() {
    super.initState();
    if (_spinning) _c.repeat();
  }

  @override
  void didUpdateWidget(_MarkPull old) {
    super.didUpdateWidget(old);
    if (old.mode != widget.mode) {
      if (widget.mode == RefreshIndicatorMode.armed) HapticFeedback.selectionClick();
      if (_spinning && !_c.isAnimating) {
        _c.repeat();
      } else if (!_spinning && _c.isAnimating) {
        _c.stop();
        _c.value = 0;
      }
    }
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = widget.trigger <= 0 ? 1.0 : (widget.pulled / widget.trigger).clamp(0.0, 1.0);
    final shrinking = widget.mode == RefreshIndicatorMode.done;
    final gone = (widget.pulled / widget.extent).clamp(0.0, 1.0);
    return Center(
      child: Opacity(
        opacity: shrinking ? gone : 1,
        child: Transform.scale(
          scale: shrinking ? .6 + .4 * gone : 1,
          child: SizedBox(
            width: 36,
            height: 36,
            child: RepaintBoundary(
              child: CustomPaint(painter: _MarkPainter(loop: _spinning ? _c : null, assemble: p, color: C.teal)),
            ),
          ),
        ),
      ),
    );
  }
}

/// Lets a bottom sheet follow the finger down and be flicked away, like an iOS sheet.
/// Past the halfway-ish point (or a quick flick) it closes; otherwise it springs back.
class _SheetDrag extends StatefulWidget {
  final Widget child;
  final ValueNotifier<bool> flung;
  const _SheetDrag({required this.child, required this.flung});
  @override
  State<_SheetDrag> createState() => _SheetDragState();
}

class _SheetDragState extends State<_SheetDrag> with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController.unbounded(vsync: this, value: 0);
  bool _closing = false;
  static final _snap = IosSpring.smooth(.35);
  static final _fling = IosSpring.smooth(.30);
  static const _maxUp = 18.0; // the stretch it approaches when pulled up (px)
  final _box = GlobalKey();

  void _update(DragUpdateDetails d) {
    if (_closing) return;
    _c.stop();
    // Where the finger is relative to the resting spot, in raw pixels (up is negative). Past the
    // resting spot the sheet follows the UIKit rubber band, so it stretches a little and stops.
    final raw = _c.value < 0 ? -_rubberBandInverse(-_c.value, _maxUp) : _c.value;
    final next = raw + d.delta.dy;
    _c.value = next >= 0 ? next : -rubberBand(-next, _maxUp);
  }

  void _end(DragEndDetails d) {
    if (_closing) return;
    final v = d.velocity.pixelsPerSecond.dy;
    if (_c.value > 110 || v > 800) {
      _closing = true;
      // The sheet keeps the speed of the finger and flies off on its own spring; the route only
      // fades the backdrop.
      widget.flung.value = true;
      final off = MediaQuery.of(context).size.height;
      _c.animateWith(SpringSimulation(_fling, _c.value, off, v));
      Navigator.of(context).maybePop();
    } else {
      _c.animateWith(SpringSimulation(_snap, _c.value, 0, v));
    }
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => GestureDetector(
        onVerticalDragUpdate: _update,
        onVerticalDragEnd: _end,
        child: AnimatedBuilder(
          animation: _c,
          child: KeyedSubtree(key: _box, child: widget.child),
          builder: (context, child) {
            final v = _c.value;
            if (v < 0) {
              // Pulled up: the sheet only stretches a little taller, its top edge rises and the
              // bottom (Continue / Done) stays exactly where it is, so no gap opens underneath.
              final measured = _box.currentContext?.size?.height ?? 0;
              final h = measured > 0 ? measured : 600.0;
              return Transform(
                alignment: Alignment.bottomCenter,
                transform: Matrix4.diagonal3Values(1, 1 - v / h, 1),
                child: child,
              );
            }
            return Transform.translate(offset: Offset(0, v), child: child);
          },
        ),
      );
}


// ------------------------------------------------------------------ liquid glass pop-ups
// iOS 26 style: a pop-up grows out of the spot you tapped like a drop of glass, wobbling a little as
// it stretches, blurred at first and sharp when it settles. Closing pulls it back into that spot.

/// Where the last finger touched the screen (recorded in main.dart), so a pop-up can grow from there.
class LastTap {
  static Offset? _pos;
  static DateTime _at = DateTime.fromMillisecondsSinceEpoch(0);
  static void set(Offset p) {
    _pos = p;
    _at = DateTime.now();
  }

  /// The tap position if it was just now, else null.
  static Offset? fresh() => _pos != null && DateTime.now().difference(_at).inMilliseconds < 2500 ? _pos : null;
}

/// A little overshoot, then it settles (a bouncy spring, like the video).
final glassSpring = SpringCurve(IosSpring.of(.42, .80));

/// A route transition that morphs the pop-up out of the last tap. [bypass] true = show it plainly
/// (used while a sheet is being flicked away). [fallback] is the grow point when there was no tap.
/// [frost] true = the pop-up is a [GlassMenuSurface]: its live background blur must be on from the very first
/// frame, so the morph must not put an Opacity / ImageFiltered layer around it (those layers hide the page
/// behind from the blur until the animation ends = the ~1 second delay). The surface fades itself instead.
RouteTransitionsBuilder glassTransition({ValueListenable<bool>? bypass, Alignment fallback = Alignment.center, Offset? origin0, bool frost = false}) {
  final origin = origin0 ?? LastTap.fresh();
  return (c, a, s, child) => _GlassMorph(animation: a, origin: origin, fallback: fallback, bypass: bypass, frost: frost, child: child);
}

/// Opening progress handed down to a [GlassMenuSurface] so it can fade its own tint and content.
class GlassFade {
  final Animation<double> value;
  bool used = false; // set by a surface that took over the fading
  GlassFade(this.value);
}

class _GlassFadeScope extends InheritedWidget {
  final GlassFade fade;
  const _GlassFadeScope({required this.fade, required super.child});
  static GlassFade? maybeOf(BuildContext c) => c.getInheritedWidgetOfExactType<_GlassFadeScope>()?.fade;
  @override
  bool updateShouldNotify(_GlassFadeScope old) => false;
}

class _OpenFade extends Animatable<double> {
  const _OpenFade();
  @override
  double transform(double t) => Curves.easeOut.transform((t.clamp(0.0, 1.0) * 2.4).clamp(0.0, 1.0).toDouble());
}

class _GlassMorph extends StatefulWidget {
  final Animation<double> animation;
  final Offset? origin;
  final Alignment fallback;
  final ValueListenable<bool>? bypass;
  final bool frost;
  final Widget child;
  const _GlassMorph({required this.animation, required this.origin, required this.fallback, required this.bypass, required this.frost, required this.child});
  @override
  State<_GlassMorph> createState() => _GlassMorphState();
}

class _GlassMorphState extends State<_GlassMorph> {
  // Keeps the pop-up's own state when the wrappers below are taken off at the end.
  final GlobalKey _key = GlobalKey();
  late final Animation<double> _t = CurvedAnimation(parent: widget.animation, curve: glassSpring, reverseCurve: iosCurve.flipped);
  late final Listenable _tick = Listenable.merge([_t, if (widget.bypass != null) widget.bypass!]);
  late final GlassFade _fade = GlassFade(_t.drive(const _OpenFade()));

  @override
  Widget build(BuildContext context) {
    // The pop-up is painted once into its own layer; each frame only moves/scales that finished picture,
    // so heavy content (lists, cards) cannot make the animation stutter.
    // A frosted pop-up is small, and a cached picture can't blur the live page behind it, so no RepaintBoundary there.
    final inner = _GlassFadeScope(fade: _fade, child: widget.child);
    final kept = KeyedSubtree(key: _key, child: widget.frost ? inner : RepaintBoundary(child: inner));
    final size = MediaQuery.sizeOf(context);
    return AnimatedBuilder(
      animation: _tick,
      child: kept,
      builder: (ctx, ch) {
        if (widget.bypass?.value == true || widget.animation.status == AnimationStatus.completed) return ch!;
        final t = _t.value;
        final open = t.clamp(0.0, 1.0).toDouble();
        final o = widget.origin;
        final al = o == null
            ? widget.fallback
            : Alignment((o.dx / size.width * 2 - 1).clamp(-1.0, 1.0).toDouble(), (o.dy / size.height * 2 - 1).clamp(-1.0, 1.0).toDouble());
        // Height leads and width follows a beat later, so it stretches like a drop instead of scaling evenly.
        final sy = .06 + .94 * t;
        final sx = .10 + .90 * math.max(0.0, (t - .07) / .93);
        // Blur only while it is small and soft (the expensive part), gone by the halfway point.
        final blur = ((1 - open / .55) * 8).clamp(0.0, 8.0).toDouble();
        final op = Curves.easeOut.transform((open * 2.4).clamp(0.0, 1.0).toDouble());
        // A frosted surface fades itself (see GlassMenuSurface); wrapping it in Opacity / ImageFiltered here
        // would make its backdrop blur see nothing until the animation is over.
        final selfFading = widget.frost && _fade.used;
        Widget w = ch!;
        if (!selfFading && blur > .6) w = ImageFiltered(imageFilter: ui.ImageFilter.blur(sigmaX: blur, sigmaY: blur), child: w);
        // filterQuality makes Flutter draw the child into a separate picture first. A frosted menu has to see the live
        // page behind it from the first frame, so it is scaled with a plain transform (no filterQuality).
        w = Transform(alignment: al, transform: Matrix4.diagonal3Values(sx, sy, 1), filterQuality: widget.frost ? null : FilterQuality.low, child: w);
        return (selfFading || op >= .999) ? w : Opacity(opacity: op, child: w);
      },
    );
  }
}

/// Drop-in for showDialog: same look, but it grows out of the tap.
Future<T?> showGlassDialog<T>({required BuildContext context, required WidgetBuilder builder, bool barrierDismissible = true}) =>
    showGeneralDialog<T>(
      context: context,
      barrierDismissible: barrierDismissible,
      barrierLabel: 'Close',
      barrierColor: Colors.black54,
      transitionDuration: glassSpring.duration,
      pageBuilder: (c, _, __) => Builder(builder: builder),
      transitionBuilder: glassTransition(fallback: Alignment.center, frost: true),
    );

/// The corner radius of every bottom sheet (iOS 26 / 27 sheets are rounder than before).
const kSheetRadius = 32.0;

/// Plain rounded sheet shapes get the shared, rounder top corners; anything else is kept as it was.
ShapeBorder _sheetShape(ShapeBorder? s) {
  if (s == null || s is RoundedRectangleBorder) {
    return const RoundedRectangleBorder(borderRadius: BorderRadius.vertical(top: Radius.circular(kSheetRadius)));
  }
  return s;
}

/// Drop-in for showModalBottomSheet (the options this app uses): grows out of the tap, can be dragged
/// down or flicked away.
Future<T?> showGlassSheet<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  bool isScrollControlled = false,
  ShapeBorder? shape,
  bool showDragHandle = false,
  Color? backgroundColor,
}) {
  final flung = ValueNotifier<bool>(false);
  final origin = LastTap.fresh();
  return Navigator.of(context, rootNavigator: true).push(PageRouteBuilder<T>(
    opaque: false,
    barrierDismissible: true,
    barrierLabel: 'Close',
    barrierColor: Colors.black54,
    transitionDuration: sheetSpring.duration,
    reverseTransitionDuration: const Duration(milliseconds: 300),
    pageBuilder: (c, a, s) {
      final theme = Theme.of(c);
      final mq = MediaQuery.of(c);
      final maxH = isScrollControlled ? mq.size.height - mq.padding.top : mq.size.height * 9 / 16;
      return Material(
        type: MaterialType.transparency,
        child: Align(
          alignment: Alignment.bottomCenter,
          child: _SheetDrag(
            flung: flung,
            child: _DropReveal(
              animation: a,
              origin: origin,
              bypass: flung,
              child: ConstrainedBox(
              constraints: BoxConstraints(maxHeight: maxH, maxWidth: 640),
              child: Material(
                color: backgroundColor ?? theme.bottomSheetTheme.backgroundColor ?? theme.colorScheme.surface,
                shape: _sheetShape(shape ?? theme.bottomSheetTheme.shape),
                clipBehavior: Clip.antiAlias,
                child: Column(mainAxisSize: MainAxisSize.min, children: [
                  if (showDragHandle)
                    Container(
                      width: 36,
                      height: 4,
                      margin: const EdgeInsets.only(top: 10, bottom: 6),
                      decoration: BoxDecoration(color: const Color(0x66FFFFFF), borderRadius: BorderRadius.circular(2)),
                    ),
                  Flexible(child: Builder(builder: builder)),
                ]),
              ),
            ),
            ),
          ),
        ),
      );
    },
  ));
}


/// The look of every pop-up menu: a dark, frosted, rounded card with a hair-thin edge (same as the
/// RAM-preview menu in Alight Motion). One place, so all menus stay identical.
class GlassMenuSurface extends StatelessWidget {
  final Widget child;
  final Color? color;
  final double radius;
  final double opacity;
  const GlassMenuSurface({super.key, required this.child, this.color, this.radius = 26, this.opacity = .80});

  Widget _card(double f, Widget content) {
    final r = BorderRadius.circular(radius);
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: r,
        boxShadow: [BoxShadow(color: const Color(0x66000000).withOpacity(.4 * f), blurRadius: 36, offset: const Offset(0, 14))],
      ),
      child: ClipRRect(
        borderRadius: r,
        child: BackdropFilter(
          filter: ui.ImageFilter.blur(sigmaX: 18, sigmaY: 18),
          child: DecoratedBox(
            decoration: BoxDecoration(
              color: (color ?? const Color(0xFF1C1C1E)).withOpacity(opacity * f),
              borderRadius: r,
              // A faint light from the top so the card still reads as glass over a flat, empty page where the blur has nothing to show.
              gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [Colors.white.withOpacity(.10 * f), const Color(0x00FFFFFF)]),
              border: Border.all(color: const Color(0x2EFFFFFF).withOpacity(.18 * f), width: 1),
            ),
            // Only the content fades; the blur layer above it is never inside an Opacity.
            child: f >= .999 ? content : Opacity(opacity: f, child: content),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final fade = _GlassFadeScope.maybeOf(context);
    if (fade == null) return _card(1, child);
    fade.used = true;
    return AnimatedBuilder(
      animation: fade.value,
      child: child,
      builder: (c, ch) => _card(fade.value.value.clamp(0.0, 1.0).toDouble(), ch!),
    );
  }
}

/// Small gray label at the top of a menu (like "RAM preview").
class GlassMenuLabel extends StatelessWidget {
  final String text;
  const GlassMenuLabel(this.text, {super.key});
  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.fromLTRB(18, 14, 18, 4),
        child: Text(text, style: const TextStyle(fontSize: 12.5, fontWeight: FontWeight.w500, color: Color(0xFF8E8E93))),
      );
}

/// A menu row with an optional check on the left and a small gray line under the title.
/// [checked] null = no check column; true / false = check shown / empty space (so titles line up).
class GlassItem<T> extends PopupMenuItem<T> {
  GlassItem({
    super.key,
    required T super.value,
    required String title,
    String? subtitle,
    bool? checked,
    super.enabled,
  }) : super(
          height: subtitle == null ? 46 : 58,
          child: Row(children: [
            if (checked != null)
              SizedBox(width: 28, child: checked ? const Icon(Icons.check_rounded, size: 18, color: Colors.white) : null),
            Flexible(
              child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text(title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 15.5, fontWeight: FontWeight.w500, color: Colors.white)),
                if (subtitle != null)
                  Padding(
                    padding: const EdgeInsets.only(top: 2),
                    child: Text(subtitle, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 12, color: Color(0xFF8E8E93))),
                  ),
              ]),
            ),
          ]),
        );
}

/// Drop-in for PopupMenuButton (the options this app uses): the menu grows out of the button as a glass
/// card, and shrinks back into it. Items are normal PopupMenuItem / PopupMenuDivider entries.
class GlassMenuButton<T> extends StatelessWidget {
  final List<PopupMenuEntry<T>> Function(BuildContext) itemBuilder;
  final void Function(T)? onSelected;
  final Widget? icon;
  final Widget? child;
  final String? tooltip;
  final Color? color;
  final EdgeInsetsGeometry padding;
  /// True for menus on a toolbar above the keyboard: the menu is drawn on the overlay instead of a new
  /// page, so the text field keeps focus, the keyboard stays up and nothing jumps while it is open.
  final bool keepKeyboard;
  /// Small gray label shown at the top of the menu.
  final String? title;
  const GlassMenuButton({
    super.key,
    this.title,
    this.keepKeyboard = false,
    required this.itemBuilder,
    this.onSelected,
    this.icon,
    this.child,
    this.tooltip,
    this.color,
    this.padding = const EdgeInsets.all(8),
  });

  void _openOverlay(BuildContext context) {
    final box = context.findRenderObject() as RenderBox;
    final r = box.localToGlobal(Offset.zero) & box.size;
    final items = itemBuilder(context);
    final overlay = Overlay.of(context, rootOverlay: true);
    var closed = false;
    late final OverlayEntry entry;
    void close([T? v]) {
      if (closed) return;
      closed = true;
      entry.remove();
      if (v != null) onSelected?.call(v);
    }

    entry = OverlayEntry(
      builder: (c) => Stack(children: [
        Positioned.fill(
          child: GestureDetector(behavior: HitTestBehavior.opaque, onTap: () => close(), child: const ColoredBox(color: Color(0x33000000))),
        ),
        TweenAnimationBuilder<double>(
          tween: Tween(begin: 0, end: 1),
          duration: const Duration(milliseconds: 140),
          curve: Curves.easeOut,
          builder: (c, t, ch) => Opacity(opacity: t, child: ch),
          child: _GlassMenuPage<T>(anchor: r, items: items, color: color, title: title, onPick: close),
        ),
      ]),
    );
    overlay.insert(entry);
  }

  Future<void> _open(BuildContext context) async {
    if (keepKeyboard) {
      _openOverlay(context);
      return;
    }
    final box = context.findRenderObject() as RenderBox;
    final r = box.localToGlobal(Offset.zero) & box.size;
    final items = itemBuilder(context);
    final v = await Navigator.of(context, rootNavigator: true).push<T>(PageRouteBuilder<T>(
      opaque: false,
      barrierDismissible: true,
      barrierLabel: 'Close',
      barrierColor: const Color(0x33000000),
      transitionDuration: glassSpring.duration,
      reverseTransitionDuration: const Duration(milliseconds: 260),
      pageBuilder: (c, a, s) => _GlassMenuPage<T>(anchor: r, items: items, color: color, title: title),
      transitionsBuilder: glassTransition(origin0: r.center, frost: true),
    ));
    if (v != null) onSelected?.call(v);
  }

  @override
  Widget build(BuildContext context) => Builder(
        builder: (ctx) => child != null
            ? GestureDetector(behavior: HitTestBehavior.opaque, onTap: () => _open(ctx), child: child)
            : IconButton(onPressed: () => _open(ctx), icon: icon ?? const Icon(Icons.more_vert_rounded), tooltip: tooltip, padding: padding),
      );
}

class _GlassMenuPage<T> extends StatelessWidget {
  final Rect anchor;
  final List<PopupMenuEntry<T>> items;
  final Color? color;
  final String? title;
  final void Function(T?)? onPick; // set when drawn on the overlay instead of as a page
  const _GlassMenuPage({required this.anchor, required this.items, this.color, this.title, this.onPick});

  @override
  Widget build(BuildContext context) {
    final mq = MediaQuery.of(context);
    final sz = mq.size;
    final up = anchor.center.dy > sz.height / 2; // buttons low on the screen open upward
    final leftSide = anchor.center.dx < sz.width / 2;
    final maxH = math.max(120.0, up ? anchor.top - 6 - mq.padding.top - 8 : sz.height - anchor.bottom - 6 - mq.padding.bottom - 8);
    final rows = <Widget>[if (title != null) GlassMenuLabel(title!)];
    for (final e in items) {
      if (e is PopupMenuItem<T>) {
        rows.add(Opacity(
          opacity: e.enabled ? 1 : .4,
          child: InkWell(
            onTap: e.enabled ? () => (onPick != null ? onPick!(e.value) : Navigator.of(context).pop(e.value)) : null,
            child: Container(
              constraints: BoxConstraints(minHeight: math.max(40.0, e.height)),
              padding: const EdgeInsets.symmetric(horizontal: 18),
              alignment: Alignment.centerLeft,
              child: DefaultTextStyle.merge(style: const TextStyle(color: Colors.white), child: e.child ?? const SizedBox()),
            ),
          ),
        ));
      } else if (e is PopupMenuDivider) {
        rows.add(const Divider(height: 1, thickness: 1, color: Color(0x1FFFFFFF)));
      }
    }
    return Material(
      type: MaterialType.transparency,
      child: Stack(children: [
        Positioned(
          left: leftSide ? math.max(8.0, anchor.left) : null,
          right: leftSide ? null : math.max(8.0, sz.width - anchor.right),
          top: up ? null : anchor.bottom + 6,
          bottom: up ? sz.height - anchor.top + 6 : null,
          child: ConstrainedBox(
            constraints: BoxConstraints(minWidth: 230, maxWidth: 310, maxHeight: maxH),
            child: GlassMenuSurface(
              color: color,
              child: SingleChildScrollView(
                padding: const EdgeInsets.symmetric(vertical: 6),
                child: IntrinsicWidth(child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: rows)),
              ),
            ),
          ),
        ),
      ]),
    );
  }
}


// ------------------------------------------------------------------ slide-up sheets
// A bottom sheet slides up from the bottom edge and slides back down when it closes (like iOS).
// Nothing is faded, blurred, clipped or scaled, so no half-transparent copy of the sheet can be
// left hanging over the page while it closes. The dim backdrop is faded by the route itself.

class _DropReveal extends StatefulWidget {
  final Animation<double> animation;
  final Offset? origin; // kept for the callers; a slide-up sheet does not need it
  final ValueListenable<bool>? bypass;
  final Widget child;
  const _DropReveal({required this.animation, required this.origin, required this.bypass, required this.child});
  @override
  State<_DropReveal> createState() => _DropRevealState();
}

class _DropRevealState extends State<_DropReveal> {
  final GlobalKey _key = GlobalKey();
  // Opens on a critically damped spring (no overshoot, so it never lifts past its resting place),
  // closes on the iOS curve. Both end exactly at 0 / 1.
  late final Animation<double> _t = CurvedAnimation(parent: widget.animation, curve: sheetSpring, reverseCurve: iosCurve.flipped);
  late final Listenable _tick = Listenable.merge([_t, if (widget.bypass != null) widget.bypass!]);

  @override
  Widget build(BuildContext context) {
    final kept = KeyedSubtree(key: _key, child: RepaintBoundary(child: widget.child));
    return AnimatedBuilder(
      animation: _tick,
      child: kept,
      builder: (ctx, ch) {
        // Being flicked away: the drag handler moves the sheet itself, so don't add a second motion.
        if (widget.bypass?.value == true || widget.animation.status == AnimationStatus.completed) return ch!;
        final t = _t.value.clamp(0.0, 1.0).toDouble();
        // 1 - t of the sheet's own height: fully below the screen at t = 0, in place at t = 1.
        return FractionalTranslation(translation: Offset(0, 1 - t), child: ch);
      },
    );
  }
}
