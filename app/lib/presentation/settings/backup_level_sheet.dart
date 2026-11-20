// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/backup.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/format.dart';
import 'backup_text.dart';

class BackupLevelSheet extends StatefulWidget {
  const BackupLevelSheet({super.key, required this.sizes});

  final Map<BackupLevel, int> sizes;

  @override
  State<BackupLevelSheet> createState() => _BackupLevelSheetState();
}

class _BackupLevelSheetState extends State<BackupLevelSheet> {
  bool _encrypt = true;

  // Scrolls on a short screen, where a sheet takes at most about half its height. The
  // switch comes first: choosing a level starts the backup.
  @override
  Widget build(BuildContext context) => SingleChildScrollView(
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        SwitchRow(
          value: _encrypt,
          onChanged: (on) => setState(() => _encrypt = on),
          title: 'Encrypt with your recovery key',
          subtitle: 'Without it, anyone with the file can see your hidden items.',
        ),
        const Divider(),
        for (final level in BackupLevel.values)
          ListRow(
            title: backupLevelName(level),
            subtitle: _levelDetail(level, widget.sizes[level] ?? 0),
            onTap: () => Navigator.pop(context, (level: level, encrypt: _encrypt)),
          ),
      ],
    ),
  );
}

String _levelDetail(BackupLevel l, int bytes) => switch (l) {
  BackupLevel.data => 'Favorites, archive, hidden and albums · ${formatBytes(bytes)}',
  BackupLevel.details => 'Also dates, places and cameras, so no original is read again · ${formatBytes(bytes)}',
  BackupLevel.complete => 'Also previews, so none download again · ${formatBytes(bytes)}',
};
