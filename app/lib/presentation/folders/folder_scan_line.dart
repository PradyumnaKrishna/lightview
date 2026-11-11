// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../domain/models/outcome.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folders_strings.dart';

/// How reading a library folder goes on this phone, as one line with an icon: muted while
/// it waits, the danger colour when the user must act. On a folder's card and its page.
class FolderScanLine extends StatelessWidget {
  const FolderScanLine({super.key, required this.scan});

  final ScanState scan;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final (icon, color) = switch (scan) {
      ScanListing(waitingFor: Cause.offline) => (Icons.cloud_off_outlined, palette.muted),
      ScanListing(waitingFor: _?) => (Icons.link_off, palette.danger),
      ScanListing() => (Icons.sync, palette.accent),
      ScanComplete() => (Icons.check_circle_outline, palette.accent),
      ScanIncomplete() => (Icons.warning_amber, palette.muted),
      ScanFailed() => (Icons.error_outline, palette.danger),
    };
    return Row(
      spacing: Space.xs,
      children: [
        Icon(icon, size: IconSizes.small, color: color),
        Expanded(child: Text(FoldersStrings.state(scan))),
      ],
    );
  }
}
