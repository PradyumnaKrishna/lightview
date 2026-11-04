// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// One square tile in a grid: the [image] (or a placeholder until it exists), an optional
/// corner [badge] (video, motion photo), and selection. While [selecting], every tile shows
/// a tick; a [selected] tile draws inwards.
///
/// A grid holds thousands of these, so a tile that is not selecting is just its image and
/// badge; padding, clipping and the tint exist only while selecting.
class MediaTile extends StatelessWidget {
  const MediaTile({
    super.key,
    required this.label,
    this.image,
    this.badge,
    this.selecting = false,
    this.selected = false,
    this.onTap,
    this.onLongPress,
  });

  /// What a screen reader says, such as "Photo, 31 October 2026, 09:14".
  final String label;
  final ImageProvider? image;
  final IconData? badge;
  final bool selecting;
  final bool selected;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final image = this.image;
    Widget picture = image == null
        ? ColoredBox(color: palette.placeholder)
        : Image(image: image, fit: BoxFit.cover, gaplessPlayback: true);
    if (selecting) {
      picture = ColoredBox(
        color: selected ? palette.accent.withValues(alpha: 0.16) : Colors.transparent,
        child: AnimatedPadding(
          duration: Motion.fast,
          padding: EdgeInsets.all(selected ? Space.m : 0),
          child: ClipRRect(borderRadius: BorderRadius.circular(selected ? Radii.s : 0), child: picture),
        ),
      );
    }
    return Semantics(
      label: label,
      button: onTap != null,
      selected: selecting ? selected : null,
      child: GestureDetector(
        onTap: onTap,
        onLongPress: onLongPress,
        child: Stack(
          fit: StackFit.expand,
          children: [
            picture,
            if (badge != null)
              Positioned(
                top: Space.xs,
                right: Space.xs,
                child: Icon(badge, size: IconSizes.small, color: palette.onMedia),
              ),
            if (selecting)
              Positioned(
                top: Space.xs,
                left: Space.xs,
                child: Icon(
                  selected ? Icons.check_circle : Icons.radio_button_unchecked,
                  size: IconSizes.regular,
                  color: selected ? palette.accent : palette.onMedia,
                ),
              ),
          ],
        ),
      ),
    );
  }
}
