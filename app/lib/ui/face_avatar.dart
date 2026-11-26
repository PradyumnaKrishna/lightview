// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';

import 'palette.dart';

/// A person's face as a circle [size] across: the square crop at [path], or the photo
/// placeholder's grey while there is none (still loading, or no kept preview yet), so a
/// grid of faces keeps its shape. [ringed] rings it in the action colour.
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
    final face = ClipOval(
      child: SizedBox.square(
        dimension: size,
        child: path == null
            ? placeholder
            : Image.file(
                File(path),
                fit: BoxFit.cover,
                // Decoded at the size shown, not the crop's.
                cacheWidth: (size * MediaQuery.devicePixelRatioOf(context)).round(),
                gaplessPlayback: true,
                errorBuilder: (_, _, _) => placeholder,
              ),
      ),
    );
    if (!ringed) return face;
    // The ring sits outside the face with a gap of the page's colour, so the face keeps its size.
    final ring = size * 0.04 + 1;
    return DecoratedBox(
      position: DecorationPosition.foreground,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(color: palette.accent, width: ring),
      ),
      child: Padding(
        padding: EdgeInsets.all(ring),
        child: ClipOval(
          child: SizedBox.square(dimension: size - 2 * ring, child: face),
        ),
      ),
    );
  }
}
