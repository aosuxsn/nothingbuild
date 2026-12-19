import 'dart:math' as math;
import 'package:flutter/material.dart' hide Text;
import 'package:flutter/physics.dart' show SpringDescription, SpringSimulation;
import '../anim.dart';
import '../theme.dart';
import '../tr.dart';

/// The "Store is closed" dialog: a small shop with its shutters down and a CLOSED sign that swings once, then the
/// message from the server. It sits on top of the Store tab only (not the whole app) and can not be closed.
/// Put it in a Stack over the Store tab's content; it dims that content and blocks taps on it.
class StoreClosedDialog extends StatelessWidget {
  final String message;
  const StoreClosedDialog({super.key, required this.message});
  @override
  Widget build(BuildContext context) => Positioned.fill(
        child: ColoredBox(
          color: Colors.black.withOpacity(.5),
          child: Center(child: _ClosedModal(message: message)),
        ),
      );
}

class _ClosedModal extends StatefulWidget {
  final String message;
  const _ClosedModal({required this.message});
  @override
  State<_ClosedModal> createState() => _ClosedModalState();
}

class _ClosedModalState extends State<_ClosedModal> with SingleTickerProviderStateMixin {
  // The sign is a pendulum: it starts tilted and settles by itself.
  late final AnimationController _swing = AnimationController.unbounded(vsync: this, value: .5);

  @override
  void initState() {
    super.initState();
    _swing.animateWith(SpringSimulation(const SpringDescription(mass: 1, stiffness: 55, damping: 2.6), .5, 0, 0));
  }

  @override
  void dispose() {
    _swing.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final avail = MediaQuery.of(context).size.width - 56;
    return Container(
      width: avail < 340 ? avail : 340,
      clipBehavior: Clip.antiAlias,
      decoration: BoxDecoration(
        color: const Color(0xFF222225),
        borderRadius: BorderRadius.circular(28),
        border: Border.all(color: const Color(0x14FFFFFF)),
        boxShadow: const [BoxShadow(color: Color(0x66000000), blurRadius: 28, offset: Offset(0, 10))],
      ),
      child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Container(
          height: 184,
          color: const Color(0xFF29292C),
          child: Stack(children: [
            Align(
              alignment: Alignment.bottomCenter,
              child: TweenAnimationBuilder<double>(
            tween: Tween(begin: 0, end: 1),
            duration: const Duration(milliseconds: 420),
            curve: Curves.easeOutCubic,
            builder: (_, t, child) => Opacity(opacity: t, child: Transform.translate(offset: Offset(0, 14 * (1 - t)), child: child)),
            child: AnimatedBuilder(
              animation: _swing,
              builder: (_, __) => CustomPaint(size: const Size(280, 170), painter: _ShopPainter(_swing.value, C.teal)),
            ),
          ),
            ),
          ]),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(24, 22, 24, 0),
          child: Column(children: [
            Text('The Store is closed right now', verbatim: true, textAlign: TextAlign.center, style: inter(21, w: FontWeight.w600, h: 1.25)),
            const SizedBox(height: 10),
            Text(widget.message, verbatim: true, textAlign: TextAlign.center, style: inter(15.5, c: const Color(0xFFB4B4B8), h: 1.45)),
          ]),
        ),
        const SizedBox(height: 28),
      ]),
    );
  }
}

/// Flat shop front in a 280 x 170 box: striped awning in the theme color, shutters down, CLOSED sign on the door.
class _ShopPainter extends CustomPainter {
  final double swing; // radians
  final Color accent;
  _ShopPainter(this.swing, this.accent);

  @override
  void paint(Canvas c, Size s) {
    final fill = Paint()..isAntiAlias = true;
    // ground
    c.drawRRect(RRect.fromLTRBR(36, 142, 244, 145, const Radius.circular(1.5)), fill..color = const Color(0x24FFFFFF));
    // building
    c.drawRRect(RRect.fromLTRBAndCorners(70, 62, 210, 142, topLeft: const Radius.circular(6), topRight: const Radius.circular(6)), fill..color = const Color(0xFF343438));
    // awning: stripes inside a trapezoid, with scallops along the bottom edge
    const n = 7;
    const x0 = 58.0, w = 164.0 / n;
    final stripeB = const Color(0xFF55555A);
    c.save();
    c.clipPath(Path()
      ..moveTo(72, 38)
      ..lineTo(208, 38)
      ..lineTo(222, 66)
      ..lineTo(58, 66)
      ..close());
    for (var i = 0; i < n; i++) {
      c.drawRect(Rect.fromLTWH(x0 + i * w, 36, w + .5, 32), fill..color = i.isEven ? accent : stripeB);
    }
    c.restore();
    for (var i = 0; i < n; i++) {
      c.drawArc(Rect.fromLTWH(x0 + i * w, 66 - w / 2, w, w), 0, math.pi, true, fill..color = i.isEven ? accent : stripeB);
    }
    // windows with the shutters down
    for (final x in [80.0, 172.0]) {
      c.drawRRect(RRect.fromLTRBR(x, 84, x + 28, 116, const Radius.circular(4)), fill..color = const Color(0xFF1B1B1D));
      final line = Paint()
        ..color = const Color(0xFF3F3F44)
        ..strokeWidth = 2
        ..strokeCap = StrokeCap.round;
      for (final y in [90.0, 98.0, 106.0, 112.0]) {
        c.drawLine(Offset(x + 3, y), Offset(x + 25, y), line);
      }
    }
    // door
    c.drawRRect(RRect.fromLTRBAndCorners(122, 90, 158, 142, topLeft: const Radius.circular(4), topRight: const Radius.circular(4)), fill..color = const Color(0xFF1B1B1D));
    c.drawCircle(const Offset(152, 120), 2, fill..color = const Color(0xFF8E8E93));
    // hanging sign (pivots on a hook at the top of the door)
    c.save();
    c.translate(140, 96);
    c.rotate(swing);
    final string = Paint()
      ..color = const Color(0xFF8E8E93)
      ..strokeWidth = 1.2;
    c.drawLine(Offset.zero, const Offset(-15, 11), string);
    c.drawLine(Offset.zero, const Offset(15, 11), string);
    c.drawRRect(RRect.fromLTRBR(-25, 10, 25, 34, const Radius.circular(4)), fill..color = const Color(0xFFF2F2F7));
    final tp = TextPainter(
      text: TextSpan(text: 'CLOSED', style: inter(10, w: FontWeight.w800, c: const Color(0xFF252A27)).copyWith(letterSpacing: 1)),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(c, Offset(-tp.width / 2, 22 - tp.height / 2));
    c.drawCircle(Offset.zero, 2.2, fill..color = const Color(0xFF8E8E93));
    c.restore();
  }

  @override
  bool shouldRepaint(_ShopPainter o) => o.swing != swing || o.accent != accent;
}
