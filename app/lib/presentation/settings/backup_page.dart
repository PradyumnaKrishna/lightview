// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../infrastructure/engine/engine_client.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'backup_strings.dart';

/// Settings › Backup and restore. Both ask for the credential first,
/// as the files list hidden items; a phone with no screen lock proceeds.
class BackupPage extends ConsumerWidget {
  const BackupPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final engine = ref.read(engineProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the sheet has them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final container = ProviderScope.containerOf(context);
    return PageScaffold(
      title: BackupStrings.title,
      body: ListView(
        children: [
          ListRow(
            icon: Icons.folder_outlined,
            title: BackupStrings.savedTo,
            subtitle: folder,
            trailing: TextButton(
              onPressed: () async {
                if (await engine.chooseBackupFolder() is Done) container.invalidate(backupFolderProvider);
              },
              child: const Text(BackupStrings.change),
            ),
          ),
          const Divider(),
          ListRow(
            icon: Icons.backup_outlined,
            title: BackupStrings.backUp,
            onTap: sizes == null ? null : () => _backUp(context, engine, sizes),
          ),
          ListRow(
            icon: Icons.restore,
            title: BackupStrings.restore,
            subtitle: BackupStrings.restoreDetail,
            onTap: () => _restore(context, engine),
          ),
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(BackupStrings.note, style: TextStyle(color: context.palette.muted)),
          ),
        ],
      ),
    );
  }

  /// The credential, unless the phone has no screen lock.
  static Future<bool> _unlocked(EngineClient engine, String reason) async =>
      await engine.authenticate(reason) != AuthOutcome.failed;

  Future<void> _backUp(BuildContext context, EngineClient engine, Map<BackupKind, int> sizes) async {
    if (!await _unlocked(engine, BackupStrings.authBackUp) || !context.mounted) return;
    final kind = await showSheet<BackupKind>(
      context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final k in BackupKind.values)
            ListRow(
              title: BackupStrings.kind(k),
              subtitle: BackupStrings.kindDetail(k, sizes[k] ?? 0),
              onTap: () => Navigator.pop(context, k),
            ),
        ],
      ),
    );
    if (kind == null || !context.mounted) return;
    final saved = await showDialog<String>(
      context: context,
      barrierDismissible: false,
      builder: (_) => _BackupDialog(events: engine.backUp(kind)),
    );
    if (saved != null && context.mounted) showToast(context, BackupStrings.saved(saved));
  }

  Future<void> _restore(BuildContext context, EngineClient engine) async {
    if (!await _unlocked(engine, BackupStrings.authRestore)) return;
    final picked = await engine.pickRestoreFile();
    if (picked is! Done<PickedFile>) {
      if (picked case Failed(:final cause) when context.mounted) {
        await tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause));
      }
      return;
    }
    final file = picked.value;
    final restoreFile = await engine.inspect(file);
    if (!context.mounted) return;
    switch (restoreFile) {
      case ChoicesFile():
        final message = switch (await engine.importChoices(file)) {
          Done(:final value) => BackupStrings.report(value),
          Failed(:final cause) => BackupStrings.failed(cause),
          Cancelled() => null,
        };
        if (message != null && context.mounted) await tell(context, title: BackupStrings.imported, message: message);
      case final FullBackup backup:
        if (!await _confirmReplace(context, backup)) return;
        final staged = await engine.stageRestore(file);
        if (!context.mounted) return;
        if (staged case Failed(:final cause)) {
          return tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause));
        }
        final restart = await showDialog<bool>(
          context: context,
          barrierDismissible: false,
          builder: (context) => AlertDialog(
            title: const Text(BackupStrings.staged),
            content: const Text(BackupStrings.stagedMessage),
            actions: [
              FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text(BackupStrings.restart)),
            ],
          ),
        );
        if (restart ?? false) await engine.restart();
      case UnusableFile(:final damaged):
        await tell(
          context,
          title: BackupStrings.restore,
          message: damaged ? BackupStrings.damaged : BackupStrings.unusable,
        );
    }
  }

  /// A backup of other folders says which, and asks.
  Future<bool> _confirmReplace(BuildContext context, FullBackup backup) async =>
      await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text(BackupStrings.restoreTitle),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.s,
            children: [
              Text(BackupStrings.full(backup)),
              if (!backup.sameFolders) ...[
                const Text(BackupStrings.otherFolders),
                for (final f in backup.folders) Text('· $f'),
              ],
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false), child: const Text(BackupStrings.cancel)),
            FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text(BackupStrings.replace)),
          ],
        ),
      ) ??
      false;
}

/// Follows one backup: progress, then closes once with where it was saved, or shows why
/// it failed with Close. Subscribes once, so a rebuild never starts another backup.
class _BackupDialog extends StatefulWidget {
  const _BackupDialog({required this.events});

  final Stream<BackupEvent> events;

  @override
  State<_BackupDialog> createState() => _BackupDialogState();
}

class _BackupDialogState extends State<_BackupDialog> {
  late final StreamSubscription<BackupEvent> _subscription;
  BackupEvent? _last;

  @override
  void initState() {
    super.initState();
    _subscription = widget.events.listen(
      (event) {
        if (event case BackupSaved(:final path)) {
          unawaited(_subscription.cancel());
          if (mounted) Navigator.pop(context, path);
        } else {
          setState(() => _last = event);
        }
      },
      onError: (Object _) => setState(() => _last = const BackupFailed(Cause.unknown)),
      onDone: () {
        // Ended without saying where it saved: a failure.
        if (mounted && _last is! BackupFailed) setState(() => _last = const BackupFailed(Cause.unknown));
      },
    );
  }

  @override
  void dispose() {
    unawaited(_subscription.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => switch (_last) {
    BackupFailed(:final cause) => AlertDialog(
      title: const Text(BackupStrings.backupFailed),
      content: Text(BackupStrings.failed(cause)),
      actions: [TextButton(onPressed: () => Navigator.pop(context), child: const Text(BackupStrings.close))],
    ),
    final last => AlertDialog(
      title: const Text(BackupStrings.backingUp),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.s,
        children: [
          ProgressLine(value: last is BackupCopying && last.total > 0 ? last.copied / last.total : null),
          if (last is BackupCopying) Text(BackupStrings.progress(last)),
        ],
      ),
    ),
  };
}
