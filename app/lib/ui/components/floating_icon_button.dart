// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class FloatingIconButton extends StatelessWidget {
  const FloatingIconButton({
    super.key,
    required this.icon,
    required this.tooltip,
    required this.onPressed,
    this.size = ControlSizes.compact,
  });

  final IconData icon;
  final String tooltip;
  final VoidCallback? onPressed;
  final double size;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Material(
      color: palette.raised,
      shape: const CircleBorder(),
      elevation: Elevations.floating,
      child: IconButton(
        tooltip: tooltip,
        iconSize: size < minTouchTarget ? IconSizes.compact : IconSizes.regular,
        padding: EdgeInsets.zero,
        style: IconButton.styleFrom(
          foregroundColor: palette.text,
          minimumSize: Size.square(size),
          fixedSize: Size.square(size),
          tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        ),
        icon: Icon(icon),
        onPressed: onPressed,
      ),
    );
  }
}
