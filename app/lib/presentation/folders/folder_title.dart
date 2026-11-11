// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folders_strings.dart';

/// A library folder's name with how reading it goes on this phone, then its [counts]: a
/// check mark beside the name when up to date; otherwise the state's icon, coloured by
/// it (muted while it waits, the danger colour when the user must act), and a last line
/// saying what goes on. On a folder's card and its page.
class FolderTitle extends StatelessWidget {
  const FolderTitle({super.key, required this.folder, required this.counts});

  final LibraryFolder folder;
  final String counts;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final scan = folder.scan;
    final upToDate = scan is ScanComplete;
    final (icon, color) = switch (scan) {
      ScanListing(waitingFor: Cause.offline) => (Icons.cloud_off_outlined, palette.muted),
      ScanListing(waitingFor: _?) => (Icons.link_off, palette.danger),
      ScanListing() => (Icons.sync, palette.accent),
      ScanComplete() => (Icons.check_circle_outline, palette.accent),
      ScanIncomplete() => (Icons.warning_amber, palette.muted),
      ScanFailed() => (Icons.error_outline, palette.danger),
    };
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      spacing: Space.xs,
      children: [
        Row(
          spacing: Space.s,
          children: [
            Flexible(child: Text(folder.name, style: Theme.of(context).textTheme.titleMedium)),
            // The line below says it otherwise; up to date, the mark alone does.
            Icon(
              icon,
              size: IconSizes.small,
              color: color,
              semanticLabel: upToDate ? FoldersStrings.state(scan) : null,
            ),
          ],
        ),
        Text(counts, style: TextStyle(color: palette.muted)),
        if (!upToDate) Text(FoldersStrings.state(scan), style: TextStyle(color: palette.muted)),
      ],
    );
  }
}
