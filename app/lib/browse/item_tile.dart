// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';
import 'dart:math';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'drag_select.dart';
import 'thumb_hash.dart';

/// Grid tile for one item: its ThumbHash at once, then its thumbnail file, decoded
/// at tile size (never a master). Without either, a placeholder whose tint is stable
/// per item keeps the grid recognisable while scrolling. Favorites carry a heart;
/// a selected tile is tinted behind a check mark.
///
/// A long press is left to the page's [DragSelectRegion], which starts selecting.
class ItemTile extends StatelessWidget {
  const ItemTile({
    super.key,
    required this.item,
    required this.onOpen,
    this.selected = false,
    this.extent = tileExtent,
  });

  /// Null while the month containing this tile is still loading.
  final ItemMessage? item;

  /// Opens the item in the viewer, or toggles it while the page is selecting.
  final VoidCallback onOpen;
  final bool selected;

  /// The tile's side, which sets the size its thumbnail decodes at.
  final double extent;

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
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context), extent: extent);
    return itemHero(
      item,
      Semantics(
        label: item.name,
        button: true,
        selected: selected,
        child: InkWell(
          onTap: onOpen,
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
                if (item.isFavorite)
                  const Positioned(left: 4, bottom: 4, child: Icon(Icons.favorite, size: 16, color: Colors.white)),
                if (selected) ...[
                  ColoredBox(color: colors.primary.withValues(alpha: 0.35)),
                  Positioned(left: 4, top: 4, child: Icon(Icons.check_circle, color: colors.onPrimary)),
                ],
              ],
            ),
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

/// Wraps [child] so it flies between the grid and the viewer when an item opens or
/// closes. The flight always shows the thumbnail: building the viewer's own content
/// in flight would open the item, or its video, a second time.
///
/// The grid crops each photo to a square tile ("cover") and the viewer shows it whole
/// ("contain"), so the flight eases from one framing to the other as it goes; a fixed
/// framing would jump at one end, the photo seeming to zoom out as it lands.
Widget itemHero(ItemMessage item, Widget child) => Hero(
  tag: 'item:${item.id}',
  flightShuttleBuilder: (context, animation, direction, from, to) {
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context));
    final hash = item.thumbHash;
    final image = thumbnail ?? (hash == null ? null : ThumbHashImage(hash));
    if (image == null) return const SizedBox.shrink();
    final aspect = displayAspect(item);
    if (aspect == null) return Image(image: image, fit: BoxFit.cover, gaplessPlayback: true);
    // The route's animation runs 0 → 1 as the viewer opens and back as it closes, so
    // 0 is always the tile's framing and 1 the viewer's.
    return AnimatedBuilder(
      animation: animation,
      builder: (context, _) => LayoutBuilder(
        builder: (context, box) {
          final cover = max(box.maxWidth / aspect, box.maxHeight);
          final contain = min(box.maxWidth / aspect, box.maxHeight);
          final height = cover + (contain - cover) * Curves.easeInOut.transform(animation.value);
          return ClipRect(
            child: OverflowBox(
              maxWidth: double.infinity,
              maxHeight: double.infinity,
              child: SizedBox(
                width: height * aspect,
                height: height,
                child: Image(image: image, fit: BoxFit.fill, gaplessPlayback: true),
              ),
            ),
          );
        },
      ),
    );
  },
  child: child,
);

/// Width over height as the item displays, EXIF orientation applied; null when unknown.
double? displayAspect(ItemMessage item) {
  final width = item.width;
  final height = item.height;
  if (width == null || height == null || width <= 0 || height <= 0) return null;
  final turned = (item.orientation ?? 1) >= 5;
  return turned ? height / width : width / height;
}

/// The usual tile side: phones get 3–4 columns and tablets more.
const tileExtent = 110.0;

/// The short side of the thumbnails the engine makes (`Previews.THUMB_SHORT_EDGE` in the engine).
const thumbnailShortSide = 320;

/// Grid layout of the folder view, with [tileExtent] tiles.
const itemGridDelegate = SliverGridDelegateWithMaxCrossAxisExtent(
  maxCrossAxisExtent: tileExtent,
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

/// The item's grid thumbnail, decoded with its short side at an [extent] tile's size,
/// or null when it has none yet. Sizes round up to 64 px steps (at most the thumbnail's
/// own), so pinching between column counts reuses decoded images; the viewer's
/// placeholder uses the same provider, so it usually finds the image in the cache.
ImageProvider? thumbnailImage(ItemMessage item, double devicePixelRatio, {double extent = tileExtent}) {
  final path = item.thumbnailPath;
  if (path == null) return null;
  final side = min(thumbnailShortSide, (extent * devicePixelRatio / 64).ceil() * 64);
  final sideways = (item.orientation ?? 1) >= 5;
  final width = sideways ? item.height : item.width;
  final height = sideways ? item.width : item.height;
  final landscape = width != null && height != null && width >= height;
  return ResizeImage.resizeIfNeeded(landscape ? null : side, landscape ? side : null, FileImage(File(path)));
}
