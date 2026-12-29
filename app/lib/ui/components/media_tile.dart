// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A grid holds thousands of these, so a tile that is not selecting is just its image and
/// badges; padding and clipping exist only while selecting.
class MediaTile extends StatelessWidget {
  const MediaTile({
    super.key,
    required this.label,
    this.image,
    this.waiting = false,
    this.video = false,
    this.duration,
    this.note,
    this.badge,
    this.favorite = false,
    this.badges = true,
    this.selecting = false,
    this.selected = false,
    this.heroTag,
    this.onTap,
  });

  final String label;
  final ImageProvider? image;

  final bool waiting;

  final bool video;
  final String? duration;

  /// Where [duration] goes, in its place.
  final String? note;

  final IconData? badge;
  final bool favorite;

  /// Off while the grid flings: tiles show just their images.
  final bool badges;
  final bool selecting;
  final bool selected;

  final Object? heroTag;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final image = this.image;
    Widget picture = image == null
        ? ColoredBox(
            color: palette.placeholder,
            child: waiting ? null : Icon(video ? Icons.movie_outlined : Icons.image_outlined, color: palette.muted),
          )
        : Image(
            image: image,
            fit: BoxFit.cover,
            gaplessPlayback: true,
            errorBuilder: (context, _, _) => ColoredBox(
              color: palette.placeholder,
              child: Icon(video ? Icons.movie_outlined : Icons.image_outlined, color: palette.muted),
            ),
            // Decoded at about the tile's size, so mipmaps would cost the GPU for nothing.
            filterQuality: FilterQuality.low,
            frameBuilder: (context, child, frame, synchronous) => synchronous
                ? child
                : ColoredBox(
                    color: palette.placeholder,
                    child: AnimatedOpacity(
                      opacity: frame == null ? 0 : 1,
                      duration: Motion.fast,
                      curve: Motion.standard,
                      child: child,
                    ),
                  ),
          );
    if (heroTag case final tag?) picture = Hero(tag: tag, child: picture);
    if (selecting) {
      // Captured before [picture] is reassigned: the builder runs later, during layout,
      // and reading the variable then would nest the tile inside itself without end.
      final content = picture;
      picture = ColoredBox(
        color: selected ? palette.raised : Colors.transparent,
        child: LayoutBuilder(
          builder: (context, constraints) => AnimatedPadding(
            duration: Motion.fast,
            curve: Motion.standard,
            padding: EdgeInsets.all(selected ? constraints.maxWidth * 0.08 : 0),
            child: ClipRRect(
              borderRadius: BorderRadius.circular(selected ? Radii.m : 0),
              clipBehavior: selected ? Clip.antiAlias : Clip.none,
              child: content,
            ),
          ),
        ),
      );
    }
    return Semantics(
      label: label,
      button: onTap != null,
      selected: selecting ? selected : null,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: Stack(
          fit: StackFit.expand,
          children: [
            picture,
            if (badges) ...[
              if (badge case final badge?)
                Positioned(
                  top: Space.xs,
                  right: Space.xs,
                  child: _Chip(icon: badge),
                ),
              if (video || note != null)
                Positioned(
                  bottom: Space.xs,
                  right: Space.xs,
                  child: _Chip(
                    icon: video && (note != null || duration == null) ? Icons.play_arrow_rounded : null,
                    text: note ?? duration,
                  ),
                ),
              if (favorite)
                Positioned(
                  bottom: Space.xs,
                  left: Space.xs,
                  child: Icon(Icons.favorite, size: IconSizes.badge, color: palette.onMedia),
                ),
            ],
            if (selecting)
              Positioned(
                left: Space.xs,
                top: Space.xs,
                child: SelectionTick(selected: selected),
              ),
          ],
        ),
      ),
    );
  }
}

class SelectionTick extends StatelessWidget {
  const SelectionTick({super.key, required this.selected});

  final bool selected;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Container(
      width: 22,
      height: 22,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: selected ? palette.accent : palette.shade,
        border: Border.all(color: selected ? palette.surface : palette.onMedia, width: 1.5),
        boxShadow: Shadows.tight,
      ),
      child: selected ? Icon(Icons.check_rounded, size: IconSizes.badge, color: palette.onAccent) : null,
    );
  }
}

class _Chip extends StatelessWidget {
  const _Chip({this.icon, this.text});

  final IconData? icon;
  final String? text;

  @override
  Widget build(BuildContext context) {
    final onMedia = context.palette.onMedia;
    return DecoratedBox(
      decoration: BoxDecoration(color: context.palette.scrim, borderRadius: BorderRadius.circular(Radii.xs)),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: 1),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (icon case final icon?) Icon(icon, size: IconSizes.badge, color: onMedia),
            if (text case final text?)
              Text(text, style: Theme.of(context).textTheme.labelSmall?.copyWith(color: onMedia)),
          ],
        ),
      ),
    );
  }
}
