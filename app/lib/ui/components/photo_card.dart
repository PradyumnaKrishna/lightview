// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'media_tile.dart';

/// A [picture] with its [title] on it, for something a photo stands for. While [ticked] isn't null a tap ticks it.
class PhotoCard extends StatelessWidget {
  const PhotoCard({
    super.key,
    required this.picture,
    required this.title,
    this.semanticsLabel,
    this.icon,
    this.mark,
    this.selected = false,
    this.ticked,
    required this.onTap,
    this.onLongPress,
  });

  final Widget picture;
  final String title;

  /// [title] when null.
  final String? semanticsLabel;

  /// Before the title.
  final IconData? icon;

  /// After it.
  final IconData? mark;
  final bool selected;
  final bool? ticked;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;

  /// The photos under a page's folders take it for their top corners.
  static const corner = Radius.circular(Radii.l);

  static const _shape = BorderRadius.all(corner);

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Semantics(
      button: true,
      checked: ticked,
      selected: ticked == null ? selected : null,
      excludeSemantics: true,
      label: semanticsLabel ?? title,
      onTap: onTap,
      onLongPress: onLongPress,
      child: ClipRRect(
        borderRadius: _shape,
        child: Stack(
          fit: StackFit.expand,
          children: [
            picture,
            // Keeps the title readable over any photo.
            DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.center,
                  end: Alignment.bottomCenter,
                  colors: [palette.scrim.withValues(alpha: 0), palette.scrim],
                ),
              ),
            ),
            Positioned(
              left: Space.m,
              right: Space.m,
              bottom: Space.m,
              child: Row(
                spacing: Space.xs,
                children: [
                  if (icon case final icon?) Icon(icon, size: IconSizes.small, color: palette.onMedia),
                  Expanded(
                    child: Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.titleSmall?.copyWith(color: palette.onMedia),
                    ),
                  ),
                  if (mark case final mark?) Icon(mark, size: IconSizes.small, color: palette.onMedia),
                ],
              ),
            ),
            if (selected || ticked == true)
              DecoratedBox(
                decoration: BoxDecoration(
                  border: Border.all(color: palette.accent, width: 3),
                  borderRadius: _shape,
                ),
              ),
            if (ticked case final ticked?)
              Positioned(
                left: Space.m,
                top: Space.m,
                child: SelectionTick(selected: ticked),
              ),
            Material(
              type: MaterialType.transparency,
              child: InkWell(onTap: onTap, onLongPress: onLongPress),
            ),
          ],
        ),
      ),
    );
  }
}
