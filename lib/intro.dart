import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/material.dart' hide Text;
import 'package:flutter/scheduler.dart' show SchedulerBinding;
import 'theme.dart';
import 'anim.dart';

/// Startup animation modelled on Telegram's launch. Plain dark background, no glow, no text.
///
/// 1. The logo circle starts in the background's own colour, so it seems to grow out of the background, and
///    melts smoothly into mint while it springs up to full size with a little overshoot.
/// 2. The cube is BUILT inside the circle: its left, right and top faces fly in one after another from
///    different sides, clipped by the circle (like Telegram's paper plane), and settle with a soft ease-out.
/// 3. It holds on the final frame while the home screen is built underneath, then a quick crossfade reveals it.
///
/// Timeline (seconds): 0 .. 1.0 animation, holds on the final frame, then 1.0 .. 1.2 the fade REVEALS the home screen.
class IntroSplash extends StatefulWidget {
  /// True once the home screen is mounted under this splash and it is safe to start the fade-out.
  final bool reveal;
  /// Called when the animation has reached its final frame (the home screen is mounted now).
  final VoidCallback onHold;
  final VoidCallback onDone;
  const IntroSplash({super.key, required this.reveal, required this.onHold, required this.onDone});
  @override
  State<IntroSplash> createState() => _IntroSplashState();
}

// ---------------------------------------------------------------- easing / helpers
const _out = Cubic(.22, .61, .36, 1);
const _io = Cubic(.65, .05, .36, 1);

double _seg(double t, double s, double e, [Curve c = _out]) => c.transform(((t - s) / (e - s)).clamp(0.0, 1.0));

const _total = 1.2; // seconds, whole animation
const _holdAt = 1.0; // seconds, where it waits for the home screen

/// iOS-style spring (response .25 s, damping .47): the circle goes from 60% to 100% size and overshoots a bit.
final _pop = SpringCurve(IosSpring.of(.247, .47));

class _IntroSplashState extends State<IntroSplash> with SingleTickerProviderStateMixin {
  static const _inMs = 1000, _outMs = 200;
  static const _hold = _holdAt / _total;

  late final AnimationController _c = AnimationController(vsync: this, duration: const Duration(milliseconds: 1200));
  bool _holding = false, _exiting = false;

  @override
  void initState() {
    super.initState();
    // Wait for the first frame so the animation never starts mid-build.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      _c.animateTo(_hold, duration: const Duration(milliseconds: _inMs), curve: Curves.linear).whenComplete(() {
        if (!mounted) return;
        setState(() => _holding = true);
        widget.onHold();
        _maybeExit();
      });
    });
  }

  @override
  void didUpdateWidget(covariant IntroSplash old) {
    super.didUpdateWidget(old);
    _maybeExit();
  }

  void _maybeExit() {
    if (!_holding || _exiting || !widget.reveal) return;
    _exiting = true;
    // The home screen is built right now, under the splash, and its first frames can be slow. A slow
    // frame in the middle of the fade makes it skip, so wait until frames are smooth again.
    _waitSmooth().then((_) {
      if (!mounted) return;
      _c.animateTo(1.0, duration: const Duration(milliseconds: _outMs), curve: Curves.linear).whenComplete(() {
        if (mounted) widget.onDone();
      });
    });
  }

  /// Completes after 6 quick frames in a row (each under 24 ms), or after 1.5 s at the latest.
  Future<void> _waitSmooth() {
    final done = Completer<void>();
    final started = DateTime.now();
    var good = 0;
    Duration? last;
    void tick(Duration t) {
      if (done.isCompleted) return;
      if (!mounted) {
        done.complete();
        return;
      }
      if (last != null) {
        final ms = (t - last!).inMicroseconds / 1000;
        good = ms < 24 ? good + 1 : 0;
      }
      last = t;
      if (good >= 6 || DateTime.now().difference(started).inMilliseconds > 1500) {
        done.complete();
        return;
      }
      SchedulerBinding.instance.scheduleFrameCallback(tick); // keeps frames coming while the screen is still
    }
    SchedulerBinding.instance.scheduleFrameCallback(tick);
    return done.future;
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final mq = MediaQuery.of(context);
    final size = mq.size;
    // Everything is sized in units of u, so it looks the same on small and big phones.
    final u = math.min(size.width / 300, 1.4);
    final box = 125 * u; // the logo's square; the circle fills 92% of it (about half the screen width)
    return AbsorbPointer(
      child: Material(
        type: MaterialType.transparency,
        child: RepaintBoundary(
          child: AnimatedBuilder(
            animation: _c,
            builder: (_, __) {
              final T = _c.value * _total;
              final fade = 1 - _seg(T, _holdAt, _total, _io); // quick crossfade into the home screen
              final logoOut = 1 - _seg(T, _holdAt, _holdAt + .08, Curves.linear); // the logo itself vanishes first
              final emerge = _seg(T, .04, .34, Curves.easeInOut); // the circle starts as the background colour and melts into mint
              final grow = _pop.transform(((T - .06) / _pop.seconds).clamp(0.0, 1.0)); // 0 -> 1 with overshoot
              const flyC = Cubic(.16, .84, .30, 1);
              final pl = _seg(T, .14, .50, flyC); // left face, from the lower left
              final pr = _seg(T, .22, .58, flyC); // right face, from the lower right
              final pt = _seg(T, .30, .66, flyC); // top face, from above
              return Opacity(
                opacity: fade.clamp(0.0, 1.0),
                child: Stack(fit: StackFit.expand, clipBehavior: Clip.hardEdge, children: [
                  Positioned.fill(child: ColoredBox(color: C.bg)),
                  Center(
                    child: Opacity(
                      opacity: logoOut.clamp(0.0, 1.0),
                      child: Transform.scale(
                        scale: .60 + .40 * grow,
                        child: SizedBox(width: box, height: box, child: CustomPaint(painter: _LogoPainter(pl, pr, pt, emerge))),
                      ),
                    ),
                  ),
                  // Only if loading takes longer than the animation (slow network).
                  if (_holding && !widget.reveal)
                    Positioned(left: 0, right: 0, bottom: mq.padding.bottom + 80, child: const Center(child: IosSpinner(size: 22))),
                ]),
              );
            },
          ),
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------- the logo
/// The logo drawn in code on a 1024 grid, so it is sharp at any size and needs no image file: a mint circle with
/// the white cube inside. [left], [right] and [top] (0 -> 1) fly the three cube faces in from the lower left,
/// the lower right and from above; they are clipped by the circle while they move.
class _LogoPainter extends CustomPainter {
  final double left, right, top, emerge;
  const _LogoPainter(this.left, this.right, this.top, this.emerge);

  @override
  void paint(Canvas canvas, Size size) {
    canvas.save();
    canvas.scale(size.width / 1024, size.height / 1024);

    const c = Offset(512, 512);
    const r = 472.0;
    const feather = 16.0; // the edge fades out softly over this width, so it blends into the background
    final bounds = Rect.fromCircle(center: c, radius: r + 4);

    // Circle and cube are drawn on one layer, then a soft radial mask (opaque inside, fading to nothing at the
    // rim) is applied, so the edge is smooth and the flying faces fade out at the rim too.
    canvas.saveLayer(bounds, Paint());
    canvas.drawCircle(
      c, r,
      Paint()
        ..isAntiAlias = true
        ..shader = LinearGradient(
          begin: Alignment.topCenter, end: Alignment.bottomCenter,
          // at emerge 0 the circle is exactly the background colour, so it looks like it grows out of it
          colors: [Color.lerp(C.bg, const Color(0xFF4FD6A5), emerge)!, Color.lerp(C.bg, const Color(0xFF2BA77E), emerge)!],
        ).createShader(Rect.fromCircle(center: c, radius: r)),
    );

    // The cube, slightly enlarged to fill the circle, built from three faces.
    canvas.save();
    canvas.translate(512, 520);
    canvas.scale(1.32);
    canvas.translate(-512, -512);
    void face(List<Offset> pts, int alpha, double p, Offset from) {
      if (p <= 0) return;
      canvas.save();
      canvas.translate(from.dx * (1 - p), from.dy * (1 - p));
      final a = (alpha * (p / .4).clamp(0.0, 1.0)).round(); // fades in while it starts moving
      canvas.drawPath(Path()..addPolygon(pts, true), Paint()..isAntiAlias = true..color = Color.fromARGB(a, 255, 255, 255));
      canvas.restore();
    }
    face(const [Offset(326, 411), Offset(506, 515), Offset(506, 722), Offset(326, 618)], 0xE6, left, const Offset(-380, 330));
    face(const [Offset(518, 515), Offset(698, 411), Offset(698, 618), Offset(518, 722)], 0x99, right, const Offset(380, 330));
    face(const [Offset(512, 297), Offset(692, 401), Offset(512, 505), Offset(332, 401)], 0xFF, top, const Offset(0, -430));
    canvas.restore();

    // The soft edge: keeps everything inside the circle and fades it out over the last [feather] units.
    canvas.drawRect(
      bounds,
      Paint()
        ..blendMode = BlendMode.dstIn
        ..shader = RadialGradient(
          colors: const [Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0x00FFFFFF)],
          stops: [0, (r - feather) / r, 1],
        ).createShader(Rect.fromCircle(center: c, radius: r)),
    );
    canvas.restore(); // layer

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _LogoPainter o) => o.left != left || o.right != right || o.top != top || o.emerge != emerge;
}
