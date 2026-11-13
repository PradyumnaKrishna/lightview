// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'backup_strings.dart';

/// Settings › Library › Backup › Backups in Drive: how often a dated backup is saved and
/// Back up now, above the backups they make, every device's, newest first, each with its
/// device, what it holds and its size. Tapping one opens a dialog to restore from it
/// (merging: nothing made since is undone) or to revert albums and favorites to it.
class CopiesPage extends ConsumerWidget {
  const CopiesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final copies = ref.watch(syncCopiesProvider);
    final every = ref.watch(settingsProvider).value?.backupEvery;
    return PageScaffold(
      title: 'Backups in Drive',
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (every != null)
            ListRow(
              title: 'How often',
              subtitle: BackupStrings.every(every),
              onTap: () => _chooseEvery(context, ref, every),
            ),
          ListRow(title: 'Back up now', onTap: () => _backUpNow(context, ref)),
          const Divider(height: 1),
          Expanded(
            child: AsyncBody(
              values: [copies],
              errorTitle: CommonStrings.loadFailed,
              retryLabel: CommonStrings.tryAgain,
              onRetry: () => ref.invalidate(syncCopiesProvider),
              builder: (context) => copies.requireValue.isEmpty
                  ? const StateView.empty(icon: Icons.history, title: 'No backups yet.')
                  : ListView(
                      padding: const EdgeInsets.symmetric(vertical: Space.s),
                      children: [
                        for (final c in copies.requireValue)
                          ListRow(
                            title: formatWhen(c.at),
                            subtitle: '${c.device} · ${BackupStrings.level(c.level)} · ${formatBytes(c.bytes)}',
                            onTap: () => _open(context, ref, c),
                          ),
                      ],
                    ),
            ),
          ),
        ],
      ),
    );
  }

  /// Asks how often a backup is saved to Drive, and keeps the answer.
  Future<void> _chooseEvery(BuildContext context, WidgetRef ref, BackupEvery current) async {
    final every = await showDialog<BackupEvery>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('How often'),
        contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
        content: RadioGroup<BackupEvery>(
          groupValue: current,
          onChanged: (e) => Navigator.pop(context, e ?? current),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              for (final e in BackupEvery.values)
                RadioListTile(value: e, toggleable: true, title: Text(BackupStrings.every(e))),
            ],
          ),
        ),
      ),
    );
    if (every != null && every != current) {
      await ref.read(settingsClientProvider).updateSettings(SetBackupEvery(every));
    }
  }

  /// Asks for a backup in Drive now; Backup's Update now row then shows it going.
  Future<void> _backUpNow(BuildContext context, WidgetRef ref) async {
    await ref.read(syncClientProvider).backUpNow();
    if (context.mounted) showToast(context, 'Backing up…');
  }

  /// What can be done with [copy]: restore from it, or revert albums and favorites to it.
  /// Restoring merges its albums and favorites at once; its details and previews are only
  /// queued for background work, so the toast says they follow.
  Future<void> _open(BuildContext context, WidgetRef ref, SyncCopy copy) async {
    final sync = ref.read(syncClientProvider);
    final action = await showDialog<(Future<SyncProblem?> Function(), String)>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(formatWhen(copy.at)),
        content: Text(
          '${copy.device} · ${BackupStrings.level(copy.level)} · ${formatBytes(copy.bytes)}\n\n'
          'Restore brings back its photo details and previews; nothing is removed. '
          'Revert puts favorites, albums, archive and hidden back as they were then.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, (() => sync.revertChoices(copy.id), 'Reverted')),
            child: const Text('Revert'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, (
              () => sync.restoreCopy(copy.id),
              switch (copy.level) {
                BackupLevel.data => 'Restored',
                BackupLevel.details => 'Restored · photo details follow',
                BackupLevel.complete => 'Restored · details and previews follow',
              },
            )),
            child: const Text('Restore'),
          ),
        ],
      ),
    );
    if (action == null) return;
    final (run, done) = action;
    final problem = await run();
    if (!context.mounted) return;
    showToast(
      context,
      problem == null ? done : BackupStrings.syncProblem(problem),
      kind: problem == null ? ToastKind.success : ToastKind.error,
    );
  }
}
