// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// [s] is null when Drive can't be asked now. Delete ([onDelete]) lives with what it deletes,
/// and stays reachable when Drive can't be read (a fresh install whose recovery key is lost).
Future<void> showDriveSpace(BuildContext context, DriveSpace? s, {VoidCallback? onDelete}) async {
  final l10n = context.l10n;
  final parts = [
    if (s != null) ...[(l10n.backupSpaceCollections, s.choices), (l10n.backupSpacePreviews, s.previews)],
  ].where((p) => p.$2 > 0).toList();
  final muted = context.textStyles.muted;
  Widget line(String label, int bytes, {TextStyle? style}) => Row(
    children: [
      Expanded(child: Text(label, style: style)),
      Text(formatBytes(l10n, bytes), style: style),
    ],
  );
  final content = Column(
    mainAxisSize: MainAxisSize.min,
    spacing: Space.s,
    children: [
      if (s == null) Text(l10n.backupSpaceCantTell),
      for (final (label, bytes) in parts) line(label, bytes, style: muted),
      if (s != null) line(l10n.appTitle, s.total),
      if (s?.free case final free?) line(l10n.backupSpaceFreeInDrive, free),
    ],
  );
  if (onDelete == null) return tell(context, title: l10n.backupSpaceInDrive, content: content);
  final delete = await askEither(
    context,
    title: l10n.backupSpaceInDrive,
    content: content,
    action: l10n.backupDeleteFromDrive,
    cancelLabel: MaterialLocalizations.of(context).okButtonLabel,
    destructive: true,
  );
  if (delete ?? false) onDelete();
}
