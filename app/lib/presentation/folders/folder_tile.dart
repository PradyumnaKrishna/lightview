// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/photo_card.dart';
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

  @override
  Widget build(BuildContext context) {
    final hidden = !folder.shown;
    return PhotoCard(
      picture: FolderPicture(folder.cover),
      title: folder.name,
      semanticsLabel: [folder.name, if (hidden) context.l10n.foldersHidden].join(', '),
      icon: Icons.folder_outlined,
      mark: hidden ? Icons.visibility_off_outlined : null,
      ticked: selecting ? selected : null,
      onTap: onTap,
      onLongPress: onLongPress,
    );
  }
}
