// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// One destination of a [NavPill].
class NavPillItem {
  const NavPillItem({required this.icon, required this.label});

  final IconData icon;
  final String label;
}

/// Navigation floating over the bottom of the page, as Google Photos has it: a pill
/// of destinations, the chosen one filled with its icon beside its label, and a round
/// button beside the pill for search. Its colours follow the light or dark theme.
class NavPill extends StatelessWidget {
  const NavPill({
    super.key,
    required this.items,
    required this.selected,
    required this.onSelected,
    required this.onSearch,
  });

  final List<NavPillItem> items;

  /// The chosen destination's index into [items].
  final int selected;
  final ValueChanged<int> onSelected;
  final VoidCallback onSearch;

  static const _height = 48.0;

  /// Room a page leaves at its bottom so its end is not hidden under the pill.
  static const space = 96.0;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final surface = colors.surfaceContainerHigh.withValues(alpha: 0.96);
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Material(
          color: surface,
          elevation: 3,
          shadowColor: Colors.black54,
          shape: const StadiumBorder(),
          child: Padding(
            padding: const EdgeInsets.all(4),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (final (index, item) in items.indexed)
                  _Destination(item: item, chosen: index == selected, onTap: () => onSelected(index)),
              ],
            ),
          ),
        ),
        const SizedBox(width: 12),
        Material(
          color: surface,
          elevation: 3,
          shadowColor: Colors.black54,
          shape: const CircleBorder(),
          child: IconButton(
            tooltip: 'Search',
            iconSize: 24,
            constraints: const BoxConstraints.tightFor(width: _height, height: _height),
            icon: const Icon(Icons.search_rounded),
            onPressed: onSearch,
          ),
        ),
      ],
    );
  }
}

class _Destination extends StatelessWidget {
  const _Destination({required this.item, required this.chosen, required this.onTap});

  final NavPillItem item;
  final bool chosen;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Semantics(
      selected: chosen,
      button: true,
      child: Material(
        color: chosen ? colors.secondaryContainer : Colors.transparent,
        shape: const StadiumBorder(),
        child: InkWell(
          customBorder: const StadiumBorder(),
          onTap: onTap,
          child: AnimatedSize(
            duration: const Duration(milliseconds: 200),
            curve: Curves.easeOut,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 8),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (chosen) ...[
                    Icon(item.icon, size: 22, color: colors.onSecondaryContainer),
                    const SizedBox(width: 8),
                  ],
                  Text(
                    item.label,
                    style: theme.textTheme.titleSmall?.copyWith(
                      color: chosen ? colors.onSecondaryContainer : colors.onSurfaceVariant,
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
