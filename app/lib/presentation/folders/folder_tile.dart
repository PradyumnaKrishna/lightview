// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folder_picture.dart';

/// A folder inside a library folder: its picture with its name on it. While [selecting] a tap ticks it.
class FolderTile extends StatelessWidget {
  const FolderTile({
    super.key,
    required this.folder,
    required this.selecting,
    required this.selected,
    required this.onTap,
    required this.onLongPress,
  });

  final Subfolder folder;
  final bool selecting;
  final bool selected;
  final VoidCallback onTap;
  final VoidCallback onLongPress;

  /// The photos under the folders take it for their top corners.
  static const corner = Radius.circular(Radii.l);

  static const _shape = BorderRadius.all(corner);

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final hidden = !folder.shown;
    return Semantics(
      button: true,
      checked: selecting ? selected : null,
      excludeSemantics: true,
      label: [folder.name, if (hidden) context.l10n.foldersHidden].join(', '),
      onTap: onTap,
      onLongPress: onLongPress,
      child: ClipRRect(
        borderRadius: _shape,
        child: Stack(
          fit: StackFit.expand,
          children: [
            FolderPicture(folder.cover),
            // Keeps the name readable over any photo.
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
                  Icon(Icons.folder_outlined, size: IconSizes.small, color: palette.onMedia),
                  Expanded(
                    child: Text(
                      folder.name,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.titleSmall?.copyWith(color: palette.onMedia),
                    ),
                  ),
                  if (hidden) Icon(Icons.visibility_off_outlined, size: IconSizes.small, color: palette.onMedia),
                ],
              ),
            ),
            if (selected)
              DecoratedBox(
                decoration: BoxDecoration(
                  border: Border.all(color: palette.accent, width: 3),
                  borderRadius: _shape,
                ),
              ),
            if (selecting)
              Positioned(
                left: Space.m,
                top: Space.m,
                child: SelectionTick(selected: selected),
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
