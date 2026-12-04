// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/settings_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/format.dart';

/// The calling page must watch `settingsProvider` and `backupSizesProvider`: a provider
/// nothing watches is paused, and reading it here would wait for nothing.
///
/// Returns the level now set, or null when the user dismissed it and nothing changed.
Future<BackupLevel?> chooseBackupLevel(BuildContext context, WidgetRef ref, {bool firstTime = false}) async {
  final current = ref.read(settingsProvider).value?.syncBackup;
  final level = await askBackupLevel(context, ref, firstTime: firstTime);
  if (level != null && level != current) {
    await ref.read(settingsProvider.notifier).change(SetSyncBackup(level));
  }
  return level;
}

/// As [chooseBackupLevel], without keeping the answer: turning sync on keeps it only once
/// joined, so a cancelled join leaves the level as it was.
Future<BackupLevel?> askBackupLevel(BuildContext context, WidgetRef ref, {bool firstTime = false}) async {
  final current = (await ref.read(settingsProvider.future)).syncBackup;
  final sizes = ref.read(backupSizesProvider).value;
  if (!context.mounted) return null;
  return chooseOne(
    context,
    title: context.l10n.backupTitle,
    options: BackupLevel.values,
    current: current,
    plain: firstTime,
    label: (level) => context.l10n.backupChoiceName(level.name),
    detail: (level) => switch ((level, sizes?[level])) {
      (BackupLevel.data, _) => context.l10n.backupOnlyCollections,
      (_, final bytes?) => context.l10n.backupAbout(formatBytes(context.l10n, bytes)),
      (_, null) => null,
    },
  );
}
