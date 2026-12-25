// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

/// The app's flower. It opens petal by petal, once, after the page it is on has come in; Android's launch screen opens
/// the same one (`splash_icon.xml`).
class Flower extends StatefulWidget {
  const Flower({super.key, required this.size});

  final double size;

  @override
  State<Flower> createState() => _FlowerState();
}

class _FlowerState extends State<Flower> with SingleTickerProviderStateMixin {
  static const _wait = 220;
  static const _step = 60;
  static const _each = 480;
  static const _whole = _wait + 5 * _step + _each;

  late final _opening = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: _whole),
  );

  late final _petals = [
    for (var i = 0; i < 6; i++)
      CurvedAnimation(
        parent: _opening,
        curve: Interval(
          (_wait + i * _step) / _whole,
          (_wait + i * _step + _each) / _whole,
          curve: Curves.fastOutSlowIn,
        ),
      ),
  ];

  @override
  void initState() {
    super.initState();
    unawaited(_opening.forward());
  }

  @override
  void dispose() {
    for (final petal in _petals) {
      petal.dispose();
    }
    _opening.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      CustomPaint(size: Size.square(widget.size), painter: _FlowerPainter(_opening, _petals));
}

/// In the icon's own units: the flower fills [_box] around its centre at the origin.
class _FlowerPainter extends CustomPainter {
  _FlowerPainter(Listenable opening, this.petals) : super(repaint: opening);

  /// How far each has opened, clockwise from the one at the top.
  final List<Animation<double>> petals;

  static const double _box = 400;

  static final _petal = Path()..addRRect(RRect.fromLTRBR(-48, -192, 48, -14, const Radius.circular(48)));

  static final _besideHole = Path()
    ..fillType = PathFillType.evenOdd
    ..addRect(Rect.fromCircle(center: Offset.zero, radius: _box))
    ..addOval(Rect.fromCircle(center: Offset.zero, radius: 44));

  static const _colors = [
    Color(0xFF1363DF),
    Color(0xFF38BDF8),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFFF43F5E),
    Color(0xFF7C3AED),
  ];

  static final _shadow = Paint()
    ..color = const Color(0x3D0F172A)
    ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 7);

  static double _turn(int petal) => petal * math.pi / 3;

  @override
  void paint(Canvas canvas, Size size) {
    canvas
      ..translate(size.width / 2, size.height / 2)
      ..scale(size.width / _box)
      ..clipPath(_besideHole);
    for (final petal in const [0, 5, 4, 3, 2, 1]) {
      _open(canvas, petal, shadow: true, face: true);
    }
    // Each petal lies over the one after it, all the way round: the first one's right half over the second again.
    canvas.clipRect(const Rect.fromLTRB(0, -_box, _box, _box));
    canvas.save();
    canvas.clipPath(_petal.transform(Matrix4.rotationZ(_turn(1)).storage));
    _open(canvas, 0, shadow: true);
    canvas.restore();
    _open(canvas, 0, face: true);
  }

  void _open(Canvas canvas, int petal, {bool shadow = false, bool face = false}) {
    final open = petals[petal].value;
    if (open == 0) return;
    canvas
      ..save()
      ..rotate(_turn(petal) - (1 - open) * 50 * math.pi / 180)
      ..scale(open);
    if (shadow) canvas.drawPath(_petal.shift(const Offset(4, 7)), _shadow);
    if (face) canvas.drawPath(_petal, Paint()..color = _colors[petal]);
    canvas.restore();
  }

  @override
  bool shouldRepaint(_FlowerPainter old) => old.petals != petals;
}
