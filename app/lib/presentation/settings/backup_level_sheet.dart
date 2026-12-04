// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/backup.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/format.dart';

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
          title: context.l10n.backupEncrypt,
          subtitle: context.l10n.backupEncryptSubtitle,
        ),
        const Divider(),
        for (final level in BackupLevel.values)
          ListRow(
            title: context.l10n.backupLevelName(level.name),
            subtitle: _levelDetail(context.l10n, level, widget.sizes[level] ?? 0),
            onTap: () => Navigator.pop(context, (level: level, encrypt: _encrypt)),
          ),
      ],
    ),
  );
}

String _levelDetail(AppLocalizations l10n, BackupLevel l, int bytes) => switch (l) {
  BackupLevel.data => l10n.backupLevelDataDetail(formatBytes(l10n, bytes)),
  BackupLevel.details || BackupLevel.complete => l10n.backupAbout(formatBytes(l10n, bytes)),
};
