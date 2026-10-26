// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'dart:io';

import '../engine/engine_api.g.dart';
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
    final path = item.thumbnailPath;
    // Decode at the tile's physical size so the image cache holds small bitmaps only.
    final cacheWidth = (itemGridDelegate.maxCrossAxisExtent * MediaQuery.devicePixelRatioOf(context)).round();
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
              if (hash == null && path == null)
                Icon(item.isVideo ? Icons.movie_outlined : Icons.image_outlined, color: colors.onSurfaceVariant),
              if (hash != null) Image(image: ThumbHashImage(hash), fit: BoxFit.cover, gaplessPlayback: true),
              if (path != null)
                Image.file(
                  File(path),
                  key: ValueKey(path),
                  fit: BoxFit.cover,
                  cacheWidth: cacheWidth,
                  gaplessPlayback: true,
                  frameBuilder: (context, child, frame, sync) =>
                      sync ? child : AnimatedOpacity(opacity: frame == null ? 0 : 1, duration: _fade, child: child),
                  errorBuilder: (context, error, stack) => const SizedBox.shrink(),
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

const _fade = Duration(milliseconds: 150);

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

/// "0:07", "12:34", "1:02:03".
String formatDuration(Duration d) {
  final minutes = d.inMinutes.remainder(60).toString().padLeft(d.inHours > 0 ? 2 : 1, '0');
  final seconds = d.inSeconds.remainder(60).toString().padLeft(2, '0');
  return d.inHours > 0 ? '${d.inHours}:$minutes:$seconds' : '$minutes:$seconds';
}

/// Grid layout shared by the timeline and folder views: about 110 px tiles, so
/// phones get 3–4 columns and tablets more.
const itemGridDelegate = SliverGridDelegateWithMaxCrossAxisExtent(
  maxCrossAxisExtent: 110,
  mainAxisSpacing: 2,
  crossAxisSpacing: 2,
);
