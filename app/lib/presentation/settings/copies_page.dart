// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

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

/// Settings › Library › Backup › Copies: the dated copies in Drive, every device's, newest
/// first, each with its device, what it holds and its size. Tapping one opens a dialog to
/// restore from it (merging: nothing made since is undone) or to revert choices to it.
class CopiesPage extends ConsumerWidget {
  const CopiesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final copies = ref.watch(syncCopiesProvider);
    return PageScaffold(
      title: 'Copies',
      body: AsyncBody(
        values: [copies],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(syncCopiesProvider),
        builder: (context) => copies.requireValue.isEmpty
            ? const StateView.empty(icon: Icons.history, title: 'No copies in Drive yet.')
            : ListView(
                padding: const EdgeInsets.symmetric(vertical: Space.s),
                children: [
                  for (final c in copies.requireValue)
                    ListRow(
                      icon: Icons.inventory_2_outlined,
                      title: formatWhen(c.at),
                      subtitle: '${c.device} · ${BackupStrings.level(c.level)} · ${formatBytes(c.bytes)}',
                      onTap: () => _open(context, ref, c),
                    ),
                ],
              ),
      ),
    );
  }

  /// What can be done with [copy]: restore from it, or revert choices to it.
  Future<void> _open(BuildContext context, WidgetRef ref, SyncCopy copy) async {
    final sync = ref.read(syncClientProvider);
    final action = await showDialog<Future<SyncProblem?> Function()>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(formatWhen(copy.at)),
        content: Text(
          '${copy.device} · ${BackupStrings.level(copy.level)} · ${formatBytes(copy.bytes)}\n\n'
          'Restore adds what it holds; nothing made since is removed. '
          'Revert choices makes favorites, albums, archive and hidden items what they were then.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, () => sync.revertChoices(copy.id)),
            child: const Text('Revert choices'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, () => sync.restoreCopy(copy.id)),
            child: const Text('Restore'),
          ),
        ],
      ),
    );
    if (action == null) return;
    final problem = await action();
    if (!context.mounted) return;
    showToast(
      context,
      problem == null ? 'Done' : BackupStrings.syncProblem(problem),
      kind: problem == null ? ToastKind.success : ToastKind.error,
    );
  }
}
