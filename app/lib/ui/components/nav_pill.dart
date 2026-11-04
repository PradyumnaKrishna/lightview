// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

typedef NavDestination = ({IconData icon, String label});

/// The floating navigation pill, after Google Photos: one icon per destination, with the
/// selected one labelled and tinted.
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
      elevation: 3,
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
    final palette = context.palette;
    final color = selected ? palette.accent : palette.muted;
    return Semantics(
      selected: selected,
      button: true,
      label: destination.label,
      child: InkWell(
        onTap: onTap,
        customBorder: const StadiumBorder(),
        child: AnimatedContainer(
          duration: Motion.normal,
          constraints: const BoxConstraints(minHeight: minTouchTarget),
          alignment: Alignment.center,
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          decoration: ShapeDecoration(
            shape: const StadiumBorder(),
            color: selected ? palette.accent.withValues(alpha: 0.14) : Colors.transparent,
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(destination.icon, color: color),
              if (selected) ...[
                const SizedBox(width: Space.s),
                ExcludeSemantics(
                  child: Text(
                    destination.label,
                    style: TextStyle(color: color, fontWeight: FontWeight.w600),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
