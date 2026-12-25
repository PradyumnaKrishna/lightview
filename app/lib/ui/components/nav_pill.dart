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
        // Every tab as wide as the widest, so the pill keeps its size whichever is selected.
        child: IntrinsicWidth(
          child: Stack(
            children: [
              Positioned.fill(
                child: AnimatedAlign(
                  alignment: AlignmentDirectional(2 * selected / (destinations.length - 1) - 1, 0),
                  duration: Motion.normal,
                  curve: Motion.enter,
                  child: FractionallySizedBox(
                    widthFactor: 1 / destinations.length,
                    heightFactor: 1,
                    child: DecoratedBox(
                      decoration: ShapeDecoration(
                        color: Theme.of(context).colorScheme.secondaryContainer,
                        shape: const StadiumBorder(),
                      ),
                    ),
                  ),
                ),
              ),
              Row(
                children: [
                  for (final (i, d) in destinations.indexed)
                    Expanded(
                      child: _Item(destination: d, selected: i == selected, onTap: () => onSelected(i)),
                    ),
                ],
              ),
            ],
          ),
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
        type: MaterialType.transparency,
        child: InkWell(
          onTap: onTap,
          customBorder: const StadiumBorder(),
          child: ConstrainedBox(
            constraints: const BoxConstraints(minHeight: minTouchTarget),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                spacing: Space.s,
                children: [
                  Icon(destination.icon, size: IconSizes.compact, color: color),
                  Flexible(
                    child: ExcludeSemantics(
                      child: Text(
                        destination.label,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: theme.textTheme.titleSmall?.copyWith(color: color),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
