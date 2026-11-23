// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/sync.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// [s] is null when Drive can't be asked now. Delete ([onDelete]) lives with what it deletes,
/// and stays reachable when Drive can't be read (a fresh install whose recovery key is lost).
Future<void> showDriveSpace(BuildContext context, DriveSpace? s, {VoidCallback? onDelete}) {
  final parts = [
    if (s != null) ...[
      ('Collections', s.choices),
      ('Photo details', s.details),
      ('Previews', s.previews),
      ('Restore points', s.copies),
    ],
  ].where((p) => p.$2 > 0).toList();
  final muted = context.textStyles.muted;
  Widget line(String label, int bytes, {TextStyle? style}) => Row(
    children: [
      Expanded(child: Text(label, style: style)),
      Text(formatBytes(bytes), style: style),
    ],
  );
  return showDialog<void>(
    context: context,
    builder: (context) => AlertDialog(
      title: const Text('Space in Drive'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        spacing: Space.s,
        children: [
          if (s == null) const Text('Can\'t tell what Light View takes in Drive now.'),
          for (final (label, bytes) in parts) line(label, bytes, style: muted),
          if (s != null) line('Light View', s.total),
          if (s?.free case final free?) line('Free in Drive', free),
        ],
      ),
      actions: [
        if (onDelete != null)
          TextButton(
            style: TextButton.styleFrom(foregroundColor: context.palette.danger),
            onPressed: () {
              Navigator.pop(context);
              onDelete();
            },
            child: const Text('Delete from Drive…'),
          ),
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: Text(MaterialLocalizations.of(context).okButtonLabel),
        ),
      ],
    ),
  );
}
