// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// One tile of a [TileGrid]: a quiet icon and a label, with an optional line under
/// the label ([detail]) and a count at the end ([badge]).
class GridTileItem {
  const GridTileItem({required this.icon, required this.label, required this.onTap, this.detail, this.badge});

  final IconData icon;
  final String label;
  final VoidCallback onTap;

  final String? detail;

  /// A count that needs the user's attention, shown as a badge; none when null.
  final int? badge;
}

/// Links laid out as Google Photos lays out its collections: two columns of rounded
/// tiles, each an icon and a label, the group's outer corners rounder than the
/// inner ones so the tiles read as one block. Reused wherever a page offers a few
/// destinations (the Library's collections, for one).
class TileGrid extends StatelessWidget {
  const TileGrid({super.key, required this.items, this.columns = 2});

  final List<GridTileItem> items;
  final int columns;

  static const _gap = 4.0;
  static const _outer = Radius.circular(24);
  static const _inner = Radius.circular(8);

  @override
  Widget build(BuildContext context) {
    final rows = (items.length / columns).ceil();
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        children: [
          for (var row = 0; row < rows; row++) ...[
            if (row > 0) const SizedBox(height: _gap),
            IntrinsicHeight(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  for (var column = 0; column < columns; column++) ...[
                    if (column > 0) const SizedBox(width: _gap),
                    Expanded(
                      child: row * columns + column < items.length
                          ? _Tile(item: items[row * columns + column], shape: _shape(row * columns + column))
                          : const SizedBox.shrink(),
                    ),
                  ],
                ],
              ),
            ),
          ],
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
    return BorderRadius.only(
      topLeft: top && left ? _outer : _inner,
      topRight: top && right ? _outer : _inner,
      bottomLeft: bottom && left ? _outer : _inner,
      bottomRight: bottom && right ? _outer : _inner,
    );
  }
}

class _Tile extends StatelessWidget {
  const _Tile({required this.item, required this.shape});

  final GridTileItem item;
  final BorderRadius shape;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final detail = item.detail;
    final badge = item.badge;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(borderRadius: shape),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: item.onTap,
        child: Container(
          constraints: const BoxConstraints(minHeight: 68),
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          child: Row(
            children: [
              Icon(item.icon, color: colors.onSurfaceVariant),
              const SizedBox(width: 16),
              Expanded(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(item.label, style: theme.textTheme.bodyLarge, maxLines: 1, overflow: TextOverflow.ellipsis),
                    if (detail != null)
                      Text(
                        detail,
                        style: theme.textTheme.bodySmall?.copyWith(color: colors.onSurfaceVariant),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                  ],
                ),
              ),
              if (badge != null && badge > 0) Badge.count(count: badge),
            ],
          ),
        ),
      ),
    );
  }
}
