// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

/// Muted with no [onPressed], so an action that is off never looks like one that is on.
class IconAction extends StatelessWidget {
  const IconAction({super.key, required this.icon, required this.label, required this.onPressed, this.color});

  final IconData icon;
  final String label;
  final VoidCallback? onPressed;
  final Color? color;

  @override
  Widget build(BuildContext context) => Semantics(
    button: true,
    enabled: onPressed != null,
    child: Opacity(
      opacity: onPressed == null ? Opacities.disabled : 1,
      child: InkResponse(
        onTap: onPressed,
        radius: Space.xxl,
        child: Container(
          constraints: const BoxConstraints(minWidth: minTouchTarget),
          padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: Space.s),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(icon, size: IconSizes.regular, color: color),
              const SizedBox(height: Space.xs),
              Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Theme.of(context).textTheme.labelSmall?.copyWith(color: color),
              ),
            ],
          ),
        ),
      ),
    ),
  );
}
