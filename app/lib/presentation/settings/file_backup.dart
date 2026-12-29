// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/device_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/progress_dialog.dart';
import '../../ui/components/sheet.dart';
import '../../ui/format.dart';
import 'backup_level_sheet.dart';
import 'passphrase_flow.dart';

// Exports and restores ask for the credential first, as backup files hold hidden items.

Future<void> backUpToFile(BuildContext context, WidgetRef ref, Map<BackupLevel, int> sizes) async {
  final device = ref.read(deviceProvider.notifier);
  final files = ref.read(backupSizesProvider.notifier);
  final passphrase = ref.read(passphraseStateProvider.notifier);
  if (!await device.unlock(context.l10n.backupExportReason) || !context.mounted) return;
  final choice = await showSheet<({BackupLevel level, bool encrypt})>(
    context,
    builder: (context) => BackupLevelSheet(sizes: sizes),
  );
  if (choice == null) return;
  while (true) {
    if (!context.mounted) return;
    final end = await showDialog<BackupEvent>(
      context: context,
      barrierDismissible: false,
      // Back would leave the backup running unseen; it ends on its own, saved or failed.
      builder: (_) => PopScope(
        canPop: false,
        child: _BackupDialog(
          events: files.backUp(choice.level, encrypt: choice.encrypt),
          onCancel: () => unawaited(files.cancelBackUp()),
        ),
      ),
    );
    if (!context.mounted) return;
    switch (end) {
      case BackupSaved(:final path):
        return tell(context, title: context.l10n.backupExported, message: context.l10n.backupExportedIn(path));
      case BackupFailed(:final cause):
        return tell(
          context,
          title: context.l10n.backupExportFailed,
          message: context.l10n.backupFailed(cause.name),
          action: context.l10n.backupClose,
        );
      case BackupNeedsPassphrase():
        if (!await makePassphrase(context, device: device, backup: passphrase)) return;
      case _:
        return;
    }
  }
}

Future<void> restoreFromFile(BuildContext context, WidgetRef ref) async {
  final device = ref.read(deviceProvider.notifier);
  final backup = ref.read(backupSizesProvider.notifier);
  final l10n = context.l10n;
  if (!await device.unlock(l10n.backupRestoreReason)) return;
  final picked = await backup.pickRestoreFile();
  if (picked is! Done<PickedFile>) {
    if (picked case Failed(:final cause) when context.mounted) {
      await tell(context, title: l10n.backupCantRestore, message: l10n.backupFailed(cause.name));
    }
    return;
  }
  final file = picked.value;
  String? passphrase;
  var restoreFile = await backup.inspect(file);
  while (restoreFile is LockedFile) {
    if (!context.mounted) return;
    passphrase = await askPassphrase(
      context,
      device: device,
      message: l10n.backupOtherKey,
      error: restoreFile.wrong ? l10n.backupKeyIncorrect : null,
      action: l10n.commonOpen,
    );
    if (passphrase == null) return;
    restoreFile = await backup.inspect(file, passphrase: passphrase);
  }
  if (!context.mounted) return;
  switch (restoreFile) {
    case LockedFile():
      return;
    case final RefusedFile refused:
      await tell(context, title: l10n.backupCantRestore, message: l10n.backupRefused(refused.refusal.name));
    case UnreadableFile(:final cause):
      await tell(context, title: l10n.backupCantRestore, message: l10n.backupFailed(cause.name));
    case final BackupFile described:
      if (!await _confirmRestore(context, described) || !context.mounted) return;
      // A recovery key typed for the file becomes this phone's once merged, when it has
      // none: its text is kept only shortly after an unlock.
      if (passphrase != null && (!await device.unlockToKeep(l10n.backupRestoreReason) || !context.mounted)) return;
      final merging = backup.restore(file, passphrase: passphrase);
      await showDialog<void>(
        context: context,
        barrierDismissible: false,
        builder: (_) => PopScope(
          canPop: false,
          child: _RestoreDialog(merging: merging, progress: backup.restoreProgress),
        ),
      );
      final restored = await merging;
      if (!context.mounted) return;
      await tell(
        context,
        title: restored is Restored ? l10n.backupRestored : l10n.backupCantRestore,
        message: switch (restored) {
          Restored(:final report) => _report(l10n, report),
          RestoreRefused(file: RefusedFile(:final refusal)) => l10n.backupRefused(refusal.name),
          RestoreRefused(file: UnreadableFile(:final cause)) => l10n.backupFailed(cause.name),
          RestoreRefused() => l10n.backupFailed(Cause.unreadable.name),
        },
      );
  }
}

Future<bool> _confirmRestore(BuildContext context, BackupFile file) {
  final l10n = context.l10n;
  return confirm(
    context,
    title: l10n.backupRestoreTitle,
    message: [
      l10n.backupDescribe(
        formatDay(l10n, file.made),
        file.device,
        l10n.backupLevelName(file.level.name),
        formatBytes(l10n, file.bytes),
      ),
      if (file.folders.isNotEmpty) [l10n.backupFolders, for (final f in file.folders) l10n.backupFolder(f)].join('\n'),
      l10n.backupMerges(file.level.name),
    ].join('\n\n'),
    action: l10n.backupRestoreAction,
  );
}

/// Subscribes once, so a rebuild never starts another backup.
class _BackupDialog extends StatefulWidget {
  const _BackupDialog({required this.events, required this.onCancel});

  final Stream<BackupEvent> events;
  final VoidCallback onCancel;

  @override
  State<_BackupDialog> createState() => _BackupDialogState();
}

class _BackupDialogState extends State<_BackupDialog> {
  late final StreamSubscription<BackupEvent> _subscription;
  BackupEvent? _last;
  var _ended = false;

  @override
  void initState() {
    super.initState();
    _subscription = widget.events.listen(
      (event) => switch (event) {
        BackupSaved() || BackupNeedsPassphrase() || BackupCancelled() || BackupFailed() => _end(event),
        _ => setState(() => _last = event),
      },
      onError: (Object _) => _end(const BackupFailed(Cause.unknown)),
      onDone: () => _end(const BackupFailed(Cause.unknown)),
    );
  }

  /// Once only: the route stays mounted while it animates away, and a second pop would close the page under it.
  void _end(BackupEvent event) {
    if (_ended) return;
    _ended = true;
    unawaited(_subscription.cancel());
    if (mounted) Navigator.pop(context, event);
  }

  @override
  void dispose() {
    unawaited(_subscription.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => switch (_last) {
    BackupWriting(:final done, :final total) when total > 0 => ProgressDialog(
      title: context.l10n.backupExporting,
      fraction: done / total,
      lines: [context.l10n.backupExportProgress(done, total)],
      actions: [_cancel(context)],
    ),
    _ => ProgressDialog(title: context.l10n.backupExporting, actions: [_cancel(context)]),
  };

  Widget _cancel(BuildContext context) => AppButton(
    emphasis: ButtonEmphasis.plain,
    onPressed: widget.onCancel,
    label: MaterialLocalizations.of(context).cancelButtonLabel,
  );
}

class _RestoreDialog extends StatefulWidget {
  const _RestoreDialog({required this.merging, required this.progress});

  final Future<Restore> merging;
  final Stream<({int read, int total})> Function() progress;

  @override
  State<_RestoreDialog> createState() => _RestoreDialogState();
}

class _RestoreDialogState extends State<_RestoreDialog> {
  ({int read, int total})? _last;
  late final StreamSubscription<({int read, int total})> _progress;

  @override
  void initState() {
    super.initState();
    _progress = widget.progress().listen((now) => setState(() => _last = now));
    widget.merging.whenComplete(() {
      if (mounted) Navigator.pop(context);
    }).ignore();
  }

  @override
  void dispose() {
    unawaited(_progress.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = _last;
    final l10n = context.l10n;
    return ProgressDialog(
      title: l10n.backupRestoring,
      fraction: last != null && last.total > 0 ? last.read / last.total : null,
      lines: [
        switch (last) {
          null => l10n.backupReading,
          (:final read, :final total) when total > 0 => l10n.backupReadOf(
            formatBytes(l10n, read),
            formatBytes(l10n, total),
          ),
          (:final read, total: _) => l10n.backupRead(formatBytes(l10n, read)),
        },
      ],
    );
  }
}

String _report(AppLocalizations l10n, RestoreReport r) => [
  l10n.backupReport(r.marks, r.inLibrary, r.waiting),
  if (r.contents > 0) l10n.backupReportDetails(r.contents),
  if (r.skipped > 0) l10n.backupReportSkipped(r.skipped),
].join(' ');
