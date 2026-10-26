// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';
import 'dart:math';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'item_details_sheet.dart';
import 'thumb_hash.dart';

/// Grid tile for one item: its ThumbHash at once, then its thumbnail file, decoded
/// at tile size (never a master). Without either, a placeholder whose tint is stable
/// per item keeps the grid recognisable while scrolling.
class ItemTile extends StatelessWidget {
  const ItemTile({super.key, required this.item, required this.api, required this.onOpen});

  /// Null while the month containing this tile is still loading.
  final ItemMessage? item;
  final EngineHostApi api;

  /// Opens the item in the viewer; a long press shows its details instead.
  final VoidCallback onOpen;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final item = this.item;
    if (item == null) return ColoredBox(color: colors.surfaceContainerHighest);

    final hue = (item.id.hashCode % 360).abs().toDouble();
    final tint = HSLColor.fromAHSL(
      1,
      hue,
      0.25,
      Theme.of(context).brightness == Brightness.dark ? 0.25 : 0.82,
    ).toColor();
    final duration = item.durationMs;
    final hash = item.thumbHash;
    final placeholder = hash == null ? null : Image(image: ThumbHashImage(hash), fit: BoxFit.cover);
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context));
    return Semantics(
      label: item.name,
      button: true,
      child: InkWell(
        onTap: onOpen,
        onLongPress: () => showItemDetails(context, api, item.id),
        child: Ink(
          color: tint,
          child: Stack(
            fit: StackFit.expand,
            children: [
              if (thumbnail == null)
                placeholder ??
                    Icon(item.isVideo ? Icons.movie_outlined : Icons.image_outlined, color: colors.onSurfaceVariant)
              else
                Image(
                  image: thumbnail,
                  key: ValueKey(item.thumbnailPath),
                  fit: BoxFit.cover,
                  gaplessPlayback: true,
                  // The ThumbHash shows only until the thumbnail's first frame.
                  frameBuilder: (context, child, frame, sync) =>
                      sync || frame != null ? child : placeholder ?? const SizedBox.shrink(),
                  errorBuilder: (context, error, stack) => placeholder ?? const SizedBox.shrink(),
                ),
              Positioned(
                right: 4,
                top: 4,
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (item.isMotionPhoto) const _Badge(icon: Icons.motion_photos_on_outlined),
                    if (item.isLivePhoto && !item.isVideo) const _Badge(icon: Icons.motion_photos_auto_outlined),
                  ],
                ),
              ),
              if (item.isVideo && duration != null)
                Positioned(
                  right: 4,
                  bottom: 4,
                  child: _Badge(text: formatDuration(Duration(milliseconds: duration))),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _Badge extends StatelessWidget {
  const _Badge({this.icon, this.text});

  final IconData? icon;
  final String? text;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme.labelSmall?.copyWith(color: Colors.white);
    return DecoratedBox(
      decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(4)),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
        child: icon != null ? Icon(icon, size: 14, color: Colors.white) : Text(text!, style: style),
      ),
    );
  }
}

/// Grid layout shared by the timeline and folder views: about 110 px tiles, so
/// phones get 3–4 columns and tablets more.
const itemGridDelegate = SliverGridDelegateWithMaxCrossAxisExtent(
  maxCrossAxisExtent: 110,
  mainAxisSpacing: 2,
  crossAxisSpacing: 2,
);

/// Columns and row height (tile plus spacing) of [itemGridDelegate] at [width],
/// mirroring its layout, so pages can tell which items are on screen without layout.
({int columns, double rowExtent}) itemGridMetrics(double width) {
  final columns = (width / (itemGridDelegate.maxCrossAxisExtent + itemGridDelegate.crossAxisSpacing)).ceil();
  final tile = (width - itemGridDelegate.crossAxisSpacing * (columns - 1)) / columns;
  return (columns: columns, rowExtent: tile + itemGridDelegate.mainAxisSpacing);
}

/// IDs of the [items] laid out by [itemGridDelegate] at [width] that intersect the
/// vertical range [top]–[bottom], measured from the grid's top.
List<String> visibleItemIds(List<ItemMessage> items, double width, double top, double bottom) {
  final grid = itemGridMetrics(width);
  final first = max(0, (top / grid.rowExtent).floor() * grid.columns);
  final end = min(items.length, (bottom / grid.rowExtent).ceil() * grid.columns);
  return [for (var i = first; i < end; i++) items[i].id];
}

/// The item's grid thumbnail, decoded with its short side at tile size (never larger),
/// or null when it has none yet. The viewer's placeholder uses the same provider, so it
/// finds the decoded image in the cache.
ImageProvider? thumbnailImage(ItemMessage item, double devicePixelRatio) {
  final path = item.thumbnailPath;
  if (path == null) return null;
  final side = (itemGridDelegate.maxCrossAxisExtent * devicePixelRatio).round();
  final sideways = (item.orientation ?? 1) >= 5;
  final width = sideways ? item.height : item.width;
  final height = sideways ? item.width : item.height;
  final landscape = width != null && height != null && width >= height;
  return ResizeImage.resizeIfNeeded(landscape ? null : side, landscape ? side : null, FileImage(File(path)));
}
