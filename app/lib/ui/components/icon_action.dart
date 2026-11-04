// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

/// An icon with its [label] beneath, for action bars such as the viewer's and the selection's.
/// [color] defaults to the surrounding icon colour, so it reads on dark media too.
class IconAction extends StatelessWidget {
  const IconAction({super.key, required this.icon, required this.label, required this.onPressed, this.color});

  final IconData icon;
  final String label;
  final VoidCallback? onPressed;
  final Color? color;

  @override
  Widget build(BuildContext context) => InkResponse(
    onTap: onPressed,
    radius: Space.xxl,
    child: Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.m, vertical: Space.s),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: IconSizes.regular, color: color),
          const SizedBox(height: Space.xs),
          Text(label, style: Theme.of(context).textTheme.labelSmall?.copyWith(color: color)),
        ],
      ),
    ),
  );
}
