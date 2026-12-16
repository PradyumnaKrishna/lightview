// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class GridTileItem {
  const GridTileItem({required this.icon, required this.label, required this.onTap, this.badge});

  final IconData icon;
  final String label;
  final VoidCallback onTap;

  final int? badge;
}

class TileGrid extends StatelessWidget {
  const TileGrid({super.key, required this.items, this.columns = 2});

  final List<GridTileItem> items;
  final int columns;

  @override
  Widget build(BuildContext context) {
    final rows = (items.length / columns).ceil();
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l),
      child: Column(
        spacing: Space.xs,
        children: [
          for (var row = 0; row < rows; row++)
            IntrinsicHeight(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                spacing: Space.xs,
                children: [
                  for (var column = 0; column < columns; column++)
                    Expanded(
                      child: row * columns + column < items.length
                          ? _Tile(item: items[row * columns + column], shape: _shape(row * columns + column))
                          : const SizedBox.shrink(),
                    ),
                ],
              ),
            ),
        ],
      ),
    );
  }

  BorderRadius _shape(int index) {
    final column = index % columns;
    final top = index < columns;
    final bottom = index + columns >= items.length;
    final left = column == 0;
    final right = column == columns - 1 || index == items.length - 1;
    const outer = Radius.circular(Radii.l);
    const inner = Radius.circular(Radii.s);
    return BorderRadius.only(
      topLeft: top && left ? outer : inner,
      topRight: top && right ? outer : inner,
      bottomLeft: bottom && left ? outer : inner,
      bottomRight: bottom && right ? outer : inner,
    );
  }
}

class _Tile extends StatelessWidget {
  const _Tile({required this.item, required this.shape});

  final GridTileItem item;
  final BorderRadius shape;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final badge = item.badge;
    return Material(
      color: palette.raised,
      shape: RoundedRectangleBorder(borderRadius: shape),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: item.onTap,
        child: Container(
          constraints: const BoxConstraints(minHeight: 68),
          padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.m),
          child: Row(
            spacing: Space.l,
            children: [
              Icon(item.icon, color: palette.muted),
              Expanded(
                // Two lines, so a long label beside a badge ("Library health") wraps, not cuts.
                child: Text(item.label, style: text.bodyLarge, maxLines: 2, overflow: TextOverflow.ellipsis),
              ),
              if (badge != null && badge > 0) Badge.count(count: badge, backgroundColor: palette.danger),
            ],
          ),
        ),
      ),
    );
  }
}
