// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

typedef NavDestination = ({IconData icon, String label});

class NavPill extends StatelessWidget {
  const NavPill({super.key, required this.destinations, required this.selected, required this.onSelected});

  static const double height = minTouchTarget + Space.xs * 2;

  final List<NavDestination> destinations;
  final int selected;
  final ValueChanged<int> onSelected;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Material(
      color: palette.raised,
      elevation: Elevations.floating,
      shape: const StadiumBorder(),
      child: Padding(
        padding: const EdgeInsets.all(Space.xs),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final (i, d) in destinations.indexed)
              _Item(destination: d, selected: i == selected, onTap: () => onSelected(i)),
          ],
        ),
      ),
    );
  }
}

class _Item extends StatelessWidget {
  const _Item({required this.destination, required this.selected, required this.onTap});

  final NavDestination destination;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final color = selected ? colors.onSecondaryContainer : colors.onSurfaceVariant;
    return Semantics(
      selected: selected,
      button: true,
      label: destination.label,
      child: Material(
        color: selected ? colors.secondaryContainer : Colors.transparent,
        shape: const StadiumBorder(),
        child: InkWell(
          onTap: onTap,
          customBorder: const StadiumBorder(),
          child: AnimatedSize(
            duration: Motion.normal,
            curve: Motion.standard,
            child: ConstrainedBox(
              constraints: const BoxConstraints(minHeight: minTouchTarget),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (selected) ...[
                      Icon(destination.icon, size: IconSizes.compact, color: color),
                      const SizedBox(width: Space.s),
                    ],
                    ExcludeSemantics(
                      child: Text(destination.label, style: theme.textTheme.titleSmall?.copyWith(color: color)),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
