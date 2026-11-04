// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A thin, rounded progress bar: [value] from 0 to 1, or null while the amount is unknown.
class ProgressLine extends StatelessWidget {
  const ProgressLine({super.key, this.value});

  final double? value;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return ClipRRect(
      borderRadius: BorderRadius.circular(Radii.pill),
      child: LinearProgressIndicator(
        value: value,
        minHeight: Space.xs,
        color: palette.accent,
        backgroundColor: palette.divider,
      ),
    );
  }
}
