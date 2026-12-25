// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

/// A part of the path; [onTap] is null for where the user is.
typedef Crumb = ({String name, bool locked, VoidCallback? onTap});

/// Plain text: what can be gone back to in the accent colour, the current place in the text's.
class FolderPath extends StatelessWidget {
  const FolderPath(this.crumbs, {super.key});

  final List<Crumb> crumbs;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final style = Theme.of(context).textTheme.titleSmall;
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      // The current place stays in view in a deep path.
      reverse: true,
      padding: const EdgeInsets.symmetric(horizontal: Space.s),
      child: Row(
        children: [
          for (final (i, crumb) in crumbs.indexed) ...[
            if (i > 0) Text('/', style: style?.copyWith(color: palette.muted)),
            _part(crumb, style?.copyWith(color: crumb.onTap == null ? palette.text : palette.accent)),
          ],
        ],
      ),
    );
  }

  static Widget _part(Crumb crumb, TextStyle? style) => InkWell(
    onTap: crumb.onTap,
    borderRadius: BorderRadius.circular(Radii.s),
    child: ConstrainedBox(
      constraints: const BoxConstraints(minHeight: minTouchTarget),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: Space.s),
        child: Row(
          spacing: Space.xs,
          children: [
            if (crumb.locked) Icon(Icons.lock_outline, size: IconSizes.badge, color: style?.color),
            Text(crumb.name, style: style),
          ],
        ),
      ),
    ),
  );
}

String pickableName(AppLocalizations l10n, PickableFolder folder) => switch (folder.place) {
  null => folder.name,
  DrivePlace.start => l10n.foldersDrive,
  DrivePlace.myDrive => l10n.foldersMyDrive,
  DrivePlace.sharedDrives => l10n.foldersSharedDrives,
  DrivePlace.sharedWithMe => l10n.foldersSharedWithMe,
};

class FolderList extends StatelessWidget {
  const FolderList({super.key, required this.folders, required this.plain, required this.onOpen});

  final List<PickableFolder> folders;

  /// Read without a crypt config, where a name may show that one is needed.
  final bool plain;
  final ValueChanged<PickableFolder> onOpen;

  // rclone's encrypted names in base32hex: at least one 16-byte block, never a space or a capital.
  static final _encrypted = RegExp(r'^[0-9a-v]{26,}$');

  @override
  Widget build(BuildContext context) => folders.isEmpty
      ? StateView.empty(icon: Icons.folder_outlined, title: context.l10n.foldersNoneInside)
      : PageList(
          children: [
            for (final f in folders)
              ListRow(
                icon: switch (f.place) {
                  null => Icons.folder_outlined,
                  DrivePlace.start || DrivePlace.myDrive => Icons.cloud_outlined,
                  DrivePlace.sharedDrives => Icons.groups_outlined,
                  DrivePlace.sharedWithMe => Icons.people_outline,
                },
                title: pickableName(context.l10n, f),
                subtitle: plain && _encrypted.hasMatch(f.name) ? context.l10n.foldersLooksEncrypted : null,
                onTap: () => onOpen(f),
              ),
          ],
        );
}
