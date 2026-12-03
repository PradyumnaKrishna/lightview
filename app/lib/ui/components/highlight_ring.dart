// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../face_avatar.dart';
import '../palette.dart';

/// [box] is in thousandths of the upright photo (left, top, right, bottom). Taps go through.
class HighlightRing extends StatelessWidget {
  const HighlightRing({super.key, required this.box});

  final Rect box;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return IgnorePointer(
      child: LayoutBuilder(
        builder: (context, space) => CustomPaint(
          size: space.biggest,
          painter: _RingPainter(
            box.onPhoto(space.biggest),
            dim: palette.scrim,
            ring: palette.onMedia,
            edge: palette.mediaBackground,
          ),
        ),
      ),
    );
  }
}

extension PhotoPart on Rect {
  Rect onPhoto(Size size, [Offset origin = Offset.zero]) => Rect.fromLTRB(
    origin.dx + left / 1000 * size.width,
    origin.dy + top / 1000 * size.height,
    origin.dx + right / 1000 * size.width,
    origin.dy + bottom / 1000 * size.height,
  );
}

class _RingPainter extends CustomPainter {
  const _RingPainter(this.rect, {required this.dim, required this.ring, required this.edge});

  final Rect rect;
  final Color dim;
  final Color ring;
  final Color edge;

  static const _width = 2.5;

  RRect get _shape => RRect.fromRectAndRadius(rect, Radius.circular(faceMarkRadius(math.min(rect.width, rect.height))));

  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawPath(
      Path()
        ..fillType = PathFillType.evenOdd
        ..addRect(Offset.zero & size)
        ..addRRect(_shape),
      Paint()..color = dim.withValues(alpha: 0.5),
    );
    Paint stroke(Color color, double width) => Paint()
      ..style = PaintingStyle.stroke
      ..color = color
      ..strokeWidth = width;
    canvas.drawRRect(_shape, stroke(edge.withValues(alpha: 0.55), _width + 2));
    canvas.drawRRect(_shape, stroke(ring, _width));
  }

  @override
  bool shouldRepaint(_RingPainter old) => old.rect != rect || old.dim != dim || old.ring != ring || old.edge != edge;
}
