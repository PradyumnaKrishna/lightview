// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A ring on a part of a photo, with the rest dimmed and a [label] in a pill under it (above it
/// near the photo's bottom edge). Fills
/// the space of the photo it covers; [box] is the part in thousandths of the upright photo
/// (left, top, right, bottom). Taps go through to the photo.
class HighlightRing extends StatelessWidget {
  const HighlightRing({super.key, required this.box, this.label});

  final Rect box;
  final String? label;

  /// About how tall the label's pill is.
  static const _pill = 24.0;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final label = this.label;
    return IgnorePointer(
      child: LayoutBuilder(
        builder: (context, space) {
          final rect = Rect.fromLTRB(
            box.left / 1000 * space.maxWidth,
            box.top / 1000 * space.maxHeight,
            box.right / 1000 * space.maxWidth,
            box.bottom / 1000 * space.maxHeight,
          );
          return Stack(
            fit: StackFit.expand,
            clipBehavior: Clip.none,
            children: [
              CustomPaint(
                painter: _RingPainter(rect, dim: palette.scrim, ring: palette.onMedia, edge: palette.mediaBackground),
              ),
              if (label != null)
                Positioned(
                  left: rect.center.dx,
                  // Above the ring when under it would leave the photo.
                  top: rect.bottom + Space.xs + _pill > space.maxHeight ? null : rect.bottom + Space.xs,
                  bottom: rect.bottom + Space.xs + _pill > space.maxHeight
                      ? space.maxHeight - rect.top + Space.xs
                      : null,
                  child: FractionalTranslation(
                    translation: const Offset(-0.5, 0),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: Space.s, vertical: 2),
                      decoration: BoxDecoration(color: palette.scrim, borderRadius: BorderRadius.circular(Radii.pill)),
                      child: Text(
                        label,
                        maxLines: 1,
                        softWrap: false,
                        style: Theme.of(context).textTheme.labelMedium?.copyWith(color: palette.onMedia),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }
}

/// The dimmed photo with a hole at [rect], and its ring: white with a dark edge on both sides.
class _RingPainter extends CustomPainter {
  const _RingPainter(this.rect, {required this.dim, required this.ring, required this.edge});

  final Rect rect;
  final Color dim;
  final Color ring;
  final Color edge;

  static const _width = 2.5;

  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawPath(
      Path()
        ..fillType = PathFillType.evenOdd
        ..addRect(Offset.zero & size)
        ..addOval(rect),
      Paint()..color = dim.withValues(alpha: 0.5),
    );
    Paint stroke(Color color, double width) => Paint()
      ..style = PaintingStyle.stroke
      ..color = color
      ..strokeWidth = width;
    canvas.drawOval(rect, stroke(edge.withValues(alpha: 0.55), _width + 2));
    canvas.drawOval(rect, stroke(ring, _width));
  }

  @override
  bool shouldRepaint(_RingPainter old) => old.rect != rect || old.dim != dim || old.ring != ring || old.edge != edge;
}
