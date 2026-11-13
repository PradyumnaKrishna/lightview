// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class ProgressLine extends StatelessWidget {
  const ProgressLine({super.key, this.value, this.thin = false, this.onMedia = false});

  final double? value;
  final bool thin;
  final bool onMedia;

  /// Also holds the line's place while there is nothing to show.
  static const double thinHeight = 3;

  /// The track under an on-media line: faint, so the part done stands out over any photo.
  static const double _mediaTrackOpacity = 0.25;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final line = LinearProgressIndicator(
      value: value,
      minHeight: thin ? thinHeight : Space.xs,
      color: onMedia ? palette.onMedia : palette.accent,
      backgroundColor: onMedia ? palette.onMedia.withValues(alpha: _mediaTrackOpacity) : palette.divider,
    );
    return thin ? line : ClipRRect(borderRadius: BorderRadius.circular(Radii.pill), child: line);
  }
}
