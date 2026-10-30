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
    this.selecting = false,
    this.extent = tileExtent,
  });

  /// Null while the month containing this tile is still loading.
  final ItemMessage? item;

  /// Opens the item in the viewer, or toggles it while the page is selecting.
  final VoidCallback onOpen;
  final bool selected;

  /// The page is selecting: every tile shows a circle to tick, and a selected one
  /// draws in to a smaller rounded square.
  final bool selecting;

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
    // A plain gesture and colour rather than InkWell and Ink: ink paints on the
    // Material outside the grid's scroll view, which would repaint on every scroll
    // frame. The boundary keeps a thumbnail's arrival from repainting its neighbours.
    return RepaintBoundary(
      child: itemHero(
        item,
        Semantics(
          label: item.name,
          button: true,
          selected: selected,
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: onOpen,
            child: ColoredBox(
              color: selected ? colors.surfaceContainerHighest : tint,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  AnimatedPadding(
                    duration: const Duration(milliseconds: 150),
                    curve: Curves.easeOut,
                    padding: EdgeInsets.all(selected ? extent * 0.08 : 0),
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(selected ? 14 : 0),
                      child: ColoredBox(
                        color: tint,
                        child: Stack(
                          fit: StackFit.expand,
                          children: [
                            if (thumbnail == null)
                              placeholder ??
                                  Icon(
                                    item.isVideo ? Icons.movie_outlined : Icons.image_outlined,
                                    color: colors.onSurfaceVariant,
                                  )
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
                                  if (item.isLivePhoto && !item.isVideo)
                                    const _Badge(icon: Icons.motion_photos_auto_outlined),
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
                              const Positioned(
                                left: 4,
                                bottom: 4,
                                child: Icon(Icons.favorite, size: 16, color: Colors.white),
                              ),
                          ],
                        ),
                      ),
                    ),
                  ),
                  if (selecting) Positioned(left: 6, top: 6, child: _Tick(selected: selected)),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// The circle a selecting page shows on every tile: empty, or filled with a check.
class _Tick extends StatelessWidget {
  const _Tick({required this.selected});

  final bool selected;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Container(
      width: 22,
      height: 22,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: selected ? colors.primary : Colors.black12,
        border: Border.all(color: selected ? colors.surface : Colors.white, width: 1.5),
        boxShadow: const [BoxShadow(color: Colors.black26, blurRadius: 3)],
      ),
      child: selected ? Icon(Icons.check_rounded, size: 15, color: colors.onPrimary) : null,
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
/// The flight goes from the tile to the rectangle the photo takes in the viewer (its
/// shape fitted into the page), not to the whole page, and the thumbnail fills its box
/// cropped all the way ("cover"). The box's shape eases from the square tile to the
/// photo's own, so the crop melts away as it flies and it lands exactly where the
/// photo is drawn, as Immich's viewer does. Without its shape, it flies to the page.
Widget itemHero(ItemMessage item, Widget child) {
  final aspect = displayAspect(item);
  return Builder(
    builder: (context) {
      // Opening, the photo's rectangle is fitted into the screen itself: Flutter
      // re-measures the viewer mid-flight while its page is still moving in (on the
      // tablet, as a photo-sized box at the top), and a flight following that lands
      // off centre. Closing, it is fitted into the page where it is, which a swipe down
      // has shrunk and moved, so the flight starts from the photo being dragged.
      final screen = Offset.zero & MediaQuery.sizeOf(context);
      return Hero(
        tag: 'item:${item.id}',
        createRectTween: aspect == null
            ? null
            : (begin, end) => MaterialRectArcTween(
                begin: _photoRect(begin!, end!, aspect, begin),
                end: _photoRect(end, begin, aspect, screen),
              ),
        flightShuttleBuilder: (context, animation, direction, from, to) {
          final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context));
          final hash = item.thumbHash;
          final image = thumbnail ?? (hash == null ? null : ThumbHashImage(hash));
          return image == null
              ? const SizedBox.shrink()
              : Image(image: image, fit: BoxFit.cover, gaplessPlayback: true);
        },
        child: child,
      );
    },
  );
}

/// [rect] as the flight should use it: the tile as it is, or (the larger of the two,
/// the viewer) the rectangle a photo of [aspect] takes fitted and centred in [within].
Rect _photoRect(Rect rect, Rect other, double aspect, Rect within) {
  if (rect.width * rect.height <= other.width * other.height) return rect;
  final width = min(within.width, within.height * aspect);
  return Rect.fromCenter(center: within.center, width: width, height: width / aspect);
}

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
