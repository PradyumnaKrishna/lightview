// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../routing/routes.dart';
import '../../ui/components/corner_badge.dart';
import '../../ui/components/list_row.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folders_text.dart';

/// A library folder: its kind as an icon, and for a Drive folder how it stands, marked on the icon's corner.
class FolderEntry extends StatelessWidget {
  const FolderEntry({super.key, required this.folder, this.state, this.onLongPress});

  final LibraryFolder folder;

  /// Null for the phone's photos, which are read where they are.
  final FolderState? state;

  final VoidCallback? onLongPress;

  static const double _indent = Space.l + Space.m;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final state = this.state;
    final health = state?.health;
    final badge = switch (health) {
      FolderHealth.synced => (Icons.check, palette.success),
      FolderHealth.reading => (Icons.sync, palette.accent),
      FolderHealth.waiting => (Icons.schedule, palette.muted),
      FolderHealth.signedOut ||
      FolderHealth.needsConfig ||
      FolderHealth.cantRead => (Icons.priority_high, palette.danger),
      // The icon itself says it.
      FolderHealth.lost || null => null,
    };
    return ListRow(
      padding: EdgeInsets.only(left: state == null ? Space.l : _indent, right: Space.l),
      leading: SizedBox.square(
        dimension: 40,
        child: Stack(
          clipBehavior: Clip.none,
          children: [
            Positioned.fill(
              child: DecoratedBox(
                decoration: BoxDecoration(color: palette.raised, borderRadius: BorderRadius.circular(Radii.s)),
                child: Icon(switch (folder) {
                  _ when folder.onPhone => Icons.smartphone_outlined,
                  _ when health == FolderHealth.lost => Icons.folder_off_outlined,
                  _ when folder.encryption == Encryption.crypt => Icons.lock_outline,
                  _ when folder.shared => Icons.folder_shared_outlined,
                  _ => Icons.folder_outlined,
                }, color: palette.text),
              ),
            ),
            if (badge case (final icon, final color))
              Positioned(
                right: -Space.xs,
                bottom: -Space.xs,
                child: CornerBadge(icon, size: IconSizes.small, color: color, onColor: palette.background),
              ),
          ],
        ),
      ),
      title: folderName(context.l10n, folder),
      subtitle: state?.text,
      failed: switch (health) {
        FolderHealth.synced || FolderHealth.reading || FolderHealth.waiting || null => false,
        _ => true,
      },
      onTap: () => context.push(Routes.cloudFolder(folder.id)),
      onLongPress: onLongPress,
    );
  }
}
