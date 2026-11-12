// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import 'backup_strings.dart';

/// Asks what this device also backs up to Drive beside its choices, and keeps the answer
/// (`SetSyncBackup`): Backup's Also back up row, turning sync on, and the first run on a
/// new device all ask with it. A dialog of the three levels with what each takes in Drive
/// (as a backup file at that level would), the current setting picked; tapping any one,
/// the current one included, closes it.
///
/// The calling page watches `settingsProvider` and `backupSizesProvider`: a provider
/// nothing watches is paused, and reading it here would wait for nothing.
///
/// Returns the level now set, or null when the user dismissed it and nothing changed.
Future<BackupLevel?> chooseAlsoBackUp(BuildContext context, WidgetRef ref) async {
  final current = (await ref.read(settingsProvider.future)).syncBackup;
  // Null while still counted: the levels show without their sizes.
  final sizes = ref.read(backupSizesProvider).value;
  if (!context.mounted) return null;
  final level = await showDialog<BackupLevel>(
    context: context,
    builder: (context) => AlertDialog(
      title: const Text('Also back up'),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: RadioGroup<BackupLevel>(
        groupValue: current,
        // Toggleable, so tapping the current option gives null rather than nothing: it closes too.
        onChanged: (level) => Navigator.pop(context, level ?? current),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final level in BackupLevel.values)
              RadioListTile(
                value: level,
                toggleable: true,
                title: Text(BackupStrings.alsoBackUp(level)),
                subtitle: switch (sizes?[level]) {
                  final bytes? when level != BackupLevel.data => Text('About ${formatBytes(bytes)} in Drive'),
                  _ => null,
                },
              ),
          ],
        ),
      ),
    ),
  );
  if (level != null && level != current) {
    await ref.read(settingsClientProvider).updateSettings(SetSyncBackup(level));
  }
  return level;
}
