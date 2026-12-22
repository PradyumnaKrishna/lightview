// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import 'palette.dart';
import 'tokens.dart';

double faceRadius(double size) => size / 2;

double faceMarkRadius(double size) => math.max(size * Radii.faceMark, Radii.s);

class FaceAvatar extends StatelessWidget {
  const FaceAvatar({super.key, required this.path, required this.size, this.ringed = false});

  final String? path;
  final double size;
  final bool ringed;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final placeholder = ColoredBox(color: palette.placeholder);
    final path = this.path;
    final ring = ringed ? size * 0.04 + 1 : 0.0;
    final inset = ringed ? ring * 2 : 0.0;
    final faceSize = math.max(0.0, size - 2 * inset);
    final face = ClipRRect(
      borderRadius: BorderRadius.circular(faceRadius(faceSize)),
      child: SizedBox.square(
        dimension: faceSize,
        child: path == null
            ? placeholder
            : Image.file(
                File(path),
                fit: BoxFit.cover,
                // Decoded at the size shown, not the crop's.
                cacheWidth: (faceSize * MediaQuery.devicePixelRatioOf(context)).round().clamp(1, 4096),
                gaplessPlayback: true,
                frameBuilder: (_, child, frame, wasSynchronouslyLoaded) =>
                    wasSynchronouslyLoaded || frame != null ? child : placeholder,
                errorBuilder: (_, _, _) => placeholder,
              ),
      ),
    );
    if (!ringed) return face;
    // The ring sits outside the face with an equal-width gap of the page's colour.
    return Container(
      width: size,
      height: size,
      padding: EdgeInsets.all(ring),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(faceRadius(size)),
        border: Border.all(color: palette.accent, width: ring),
      ),
      child: face,
    );
  }
}
