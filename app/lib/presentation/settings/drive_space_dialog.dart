// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/sync.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// What Light View's data in Drive holds, part by part when this device can tell them
/// apart, then its total and the account's free space, with OK.
Future<void> showDriveSpace(BuildContext context, DriveSpace s) {
  final parts = [
    ('Favorites, albums and folders', s.choices),
    ('Photo details', s.details),
    ('Previews', s.previews),
    ('Backups', s.copies),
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
          for (final (label, bytes) in parts) line(label, bytes, style: muted),
          line('Light View', s.total),
          if (s.free case final free?) line('Free in Drive', free),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: Text(MaterialLocalizations.of(context).okButtonLabel),
        ),
      ],
    ),
  );
}
