// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'drag_select.dart';
import 'thumb_hash.dart';
import 'thumbnail_queue.dart';

/// Grid tile for one item: the placeholder colour ([tilePlaceholderColor]), then its
/// thumbnail file in place, decoded at tile size (never a master). Favorites carry a heart;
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
    this.order,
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

  /// The tile's position in its grid, for the grid's [ThumbnailQueue]; null decodes
  /// at once.
  final int? order;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final item = this.item;
    final tint = tilePlaceholderColor(context);
    if (item == null) return ColoredBox(color: tint);

    final duration = item.durationMs;
    // While the grid moves fast its tiles still show their thumbnails, as Google Photos
    // does, but leave out their badges until it rests.
    final moving = GridMotion.of(context);
    final thumbnail = thumbnailImage(item, MediaQuery.devicePixelRatioOf(context), extent: extent);
    final queue = order == null ? null : GridMotion.queueOf(context);
    // A plain gesture and colour rather than InkWell and Ink: ink paints on the
    // Material outside the grid's scroll view, which would repaint on every scroll
    // frame. No repaint boundary or clip of its own unless selected: grids put one
    // boundary around each row already, and a layer and an antialiased clip on every
    // tile made rasterising, not building, what slowed scrolling.
    return itemHero(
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
                    clipBehavior: selected ? Clip.antiAlias : Clip.none,
                    child: ColoredBox(
                      color: tint,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          // Not made yet: say what will be here, once the grid rests.
                          if (thumbnail == null && !moving && item.thumbnailPath == null)
                            Icon(
                              item.isVideo ? Icons.movie_outlined : Icons.image_outlined,
                              color: colors.onSurfaceVariant,
                            )
                          else if (thumbnail != null)
                            switch (queue) {
                              // Not decoded yet in a grid that orders its decodes: wait a turn.
                              final queue? when !_isDecoded(thumbnail) => _QueuedThumbnail(
                                key: ValueKey(item.thumbnailPath),
                                queue: queue,
                                order: order!,
                                image: thumbnail,
                              ),
                              _ => _thumbnail(thumbnail, item.thumbnailPath),
                            },
                          // Badges only while the grid rests.
                          if (!moving) ...[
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

/// The colour of a tile before its thumbnail shows, the same for every tile as in
/// Google Photos: #333 in the dark theme, a light grey in the light one.
Color tilePlaceholderColor(BuildContext context) =>
    Theme.of(context).brightness == Brightness.dark ? const Color(0xFF333333) : const Color(0xFFE3E3E3);

/// Whether the grid around a tile is moving fast (a fling, or its scrubber dragged).
/// Its tiles then leave out their badges until it rests.
class GridMotion extends InheritedNotifier<ValueListenable<bool>> {
  const GridMotion({super.key, required ValueListenable<bool> moving, this.queue, required super.child})
    : super(notifier: moving);

  /// Orders the grid's decodes, on screen and top to bottom first; null decodes at once.
  final ThumbnailQueue? queue;

  static bool of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<GridMotion>()?.notifier?.value ?? false;

  static ThumbnailQueue? queueOf(BuildContext context) => context.getInheritedWidgetOfExactType<GridMotion>()?.queue;
}

/// A grid thumbnail, at once when decoded and otherwise fading in over the placeholder
/// colour in 100 ms. [onShown] runs once its first frame or error is in.
Widget _thumbnail(ImageProvider image, String? path, {VoidCallback? onShown}) => Image(
  image: image,
  key: ValueKey(path),
  fit: BoxFit.cover,
  gaplessPlayback: true,
  // Decoded at about the tile's size, so mipmaps (medium, the default) would cost the
  // GPU for nothing.
  filterQuality: FilterQuality.low,
  frameBuilder: (context, child, frame, sync) {
    if (sync || frame != null) onShown?.call();
    return sync
        ? child
        : AnimatedOpacity(
            opacity: frame == null ? 0 : 1,
            duration: const Duration(milliseconds: 100),
            curve: Curves.easeOut,
            child: child,
          );
  },
  errorBuilder: (context, error, stack) {
    onShown?.call();
    return const SizedBox.shrink();
  },
);

/// A thumbnail decoded when its [ThumbnailQueue] turn comes, which it holds until its
/// first frame is in and gives back if the tile goes first.
class _QueuedThumbnail extends StatefulWidget {
  const _QueuedThumbnail({super.key, required this.queue, required this.order, required this.image});

  final ThumbnailQueue queue;
  final int order;
  final ImageProvider image;

  @override
  State<_QueuedThumbnail> createState() => _QueuedThumbnailState();
}

class _QueuedThumbnailState extends State<_QueuedThumbnail> {
  late final _turn = widget.queue.request(widget.order, () {
    if (mounted) setState(() => _started = true);
  });
  var _started = false;

  @override
  void initState() {
    super.initState();
    _turn; // asks now, in build order
  }

  @override
  void dispose() {
    _turn.end();
    super.dispose();
  }

  var _shownOnce = false;

  // Ended after the frame: ending starts the next tiles, which must not rebuild mid-build.
  void _shown() {
    if (_shownOnce) return;
    _shownOnce = true;
    WidgetsBinding.instance.addPostFrameCallback((_) => _turn.end());
  }

  @override
  Widget build(BuildContext context) =>
      _started ? _thumbnail(widget.image, null, onShown: _shown) : const SizedBox.shrink();
}

/// Whether [image] is decoded, or being decoded, in the image cache. File images find
/// their cache key synchronously, so this costs a lookup.
bool _isDecoded(ImageProvider image) {
  Object? key;
  image.obtainKey(ImageConfiguration.empty).then((k) => key = k);
  return key != null && PaintingBinding.instance.imageCache.containsKey(key!);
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
