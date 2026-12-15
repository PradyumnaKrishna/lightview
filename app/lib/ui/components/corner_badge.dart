// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';

/// A small round mark on the corner of an icon or a face. Without [edge], a ring in the page's colour
/// cuts it out of what it sits on.
class CornerBadge extends StatelessWidget {
  const CornerBadge(
    this.icon, {
    super.key,
    required this.size,
    required this.color,
    required this.onColor,
    this.iconSize,
    this.edge,
  });

  final IconData icon;
  final double size;
  final Color color;
  final Color onColor;
  final double? iconSize;
  final Color? edge;

  @override
  Widget build(BuildContext context) => Container(
    width: size,
    height: size,
    decoration: BoxDecoration(
      color: color,
      shape: BoxShape.circle,
      border: switch (edge) {
        null => Border.all(color: context.palette.background, width: 2),
        final edge => Border.all(color: edge),
      },
    ),
    child: Icon(icon, size: iconSize ?? size * 0.64, color: onColor),
  );
}
