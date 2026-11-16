// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../routing/routes.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'folders_strings.dart';

class FolderEntry extends StatelessWidget {
  const FolderEntry({super.key, required this.folder});

  final LibraryFolder folder;

  /// The folder icon's size, its badge on its corner.
  static const _iconSize = 40.0;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    // Files awaiting details may include a Live Photo's video, which the counts fold into
    // its still, so the total covers both.
    final total = max(folder.photos + folder.videos, folder.awaitingDetails);
    final read = total - folder.awaitingDetails;
    final (reading, said) = switch (folder.scan) {
      ScanListing(waitingFor: null, :final found) => (_Reading.reading, '${formatCount(found)} found'),
      ScanListing(waitingFor: Cause.offline) ||
      ScanFailed(cause: Cause.offline) => (_Reading.waiting, 'Waiting for a connection'),
      ScanListing(waitingFor: Cause.signedOut) ||
      ScanFailed(cause: Cause.signedOut) => (_Reading.needsOwner, 'Sign in to Drive to read it'),
      // The folder itself stopped answering: gone from where it was, or no access.
      ScanListing() ||
      ScanFailed(cause: Cause.noPermission) => (_Reading.needsOwner, 'Can\'t open it in Drive · Reconnect'),
      ScanFailed(cause: Cause.unreadable) => (_Reading.needsOwner, 'Can\'t read it with these keys'),
      ScanFailed(cause: Cause.noSpace) => (_Reading.needsOwner, 'Phone storage is low'),
      ScanFailed() => (_Reading.needsOwner, 'Couldn\'t read it · Check now'),
      ScanIncomplete(:final at) => (_Reading.waiting, 'Partly read ${formatWhen(at)}'),
      ScanComplete() when folder.awaitingDetails > 0 => (
        _Reading.reading,
        '${formatCount(read)} of ${formatCount(total)}',
      ),
      ScanComplete() => (_Reading.upToDate, 'Up to date'),
    };
    final contents = [
      FoldersStrings.contents(photos: folder.photos, videos: folder.videos, folders: 0),
      if (folder.encryption == Encryption.crypt) 'Encrypted',
    ].where((part) => part.isNotEmpty).join(' · ');
    final (badge, color) = switch (reading) {
      _Reading.upToDate => (Icons.check, palette.accent),
      _Reading.reading => (Icons.sync, palette.accent),
      _Reading.needsOwner => (Icons.priority_high, palette.danger),
      _Reading.waiting when folder.scan is ScanIncomplete => (Icons.pause, palette.muted),
      _Reading.waiting => (Icons.cloud_off, palette.muted),
    };
    final line = switch (reading) {
      _Reading.reading => Row(
        spacing: Space.s,
        children: [
          Expanded(child: ProgressLine(value: folder.scan is ScanComplete ? read / total : null)),
          Text(said, style: context.textStyles.muted),
        ],
      ),
      _Reading.needsOwner => Text(said, style: context.textStyles.danger),
      _ when contents.isEmpty => null,
      _ => Text(contents, style: context.textStyles.muted),
    };
    void open() => context.push(Routes.cloudFolder(folder.id));
    return Semantics(
      button: true,
      excludeSemantics: true,
      label: [
        folder.name,
        if (contents.isNotEmpty) contents,
        reading == _Reading.reading ? 'Reading, $said' : said,
      ].join(', '),
      onTap: open,
      child: InkWell(
        onTap: open,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.s, Space.m),
          child: Row(
            spacing: Space.m,
            children: [
              SizedBox.square(
                dimension: _iconSize,
                child: Stack(
                  children: [
                    Icon(Icons.folder, size: _iconSize, color: palette.accent),
                    Positioned(
                      right: 0,
                      bottom: 0,
                      child: _Badge(icon: badge, color: color),
                    ),
                  ],
                ),
              ),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  spacing: Space.xs,
                  children: [
                    Text(
                      folder.name,
                      style: Theme.of(context).textTheme.titleMedium,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    ?line,
                  ],
                ),
              ),
              Icon(Icons.chevron_right, color: palette.muted),
            ],
          ),
        ),
      ),
    );
  }
}

enum _Reading { upToDate, reading, waiting, needsOwner }

class _Badge extends StatelessWidget {
  const _Badge({required this.icon, required this.color});

  final IconData icon;
  final Color color;

  @override
  Widget build(BuildContext context) {
    final background = context.palette.background;
    return Container(
      width: IconSizes.small,
      height: IconSizes.small,
      decoration: BoxDecoration(
        color: color,
        shape: BoxShape.circle,
        border: Border.all(color: background, width: 2),
      ),
      child: Icon(icon, size: IconSizes.badge, color: background),
    );
  }
}
