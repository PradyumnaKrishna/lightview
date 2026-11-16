// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../infrastructure/engine/clients.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/progress_dialog.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import 'backup_level_sheet.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';

// Backup › To a file: saving a backup file and restoring one. Both
// ask for the credential first, as the files hold hidden items; a phone with no screen
// lock proceeds.

/// Saves a backup file: the level and whether it is encrypted picked in a sheet, its
/// progress, then where it went. An encrypted backup the engine finds no passphrase for
/// makes one first, then starts again.
Future<void> backUpToFile(
  BuildContext context,
  DeviceClient device,
  BackupClient backup,
  Map<BackupLevel, int> sizes,
) async {
  if (!await unlocked(device, 'Save a backup') || !context.mounted) return;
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
        child: _BackupDialog(events: backup.backUp(choice.level, encrypt: choice.encrypt)),
      ),
    );
    if (!context.mounted) return;
    if (end case BackupSaved(:final path)) {
      showToast(context, BackupStrings.saved(path));
      return;
    }
    if (end is! BackupNeedsPassphrase || !await makePassphrase(context, device: device, backup: backup)) return;
  }
}

const _cantRestore = 'Couldn\'t restore';

/// Restores a backup file the user picks: asked for its passphrase when this phone has
/// none for it, described, and merged once the user agrees; whatever stops it, said.
Future<void> restoreFromFile(BuildContext context, DeviceClient device, BackupClient backup) async {
  if (!await unlocked(device, 'Restore a backup')) return;
  final picked = await backup.pickRestoreFile();
  if (picked is! Done<PickedFile>) {
    if (picked case Failed(:final cause) when context.mounted) {
      await tell(context, title: _cantRestore, message: BackupStrings.failed(cause));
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
      message: 'This backup was made with another recovery key.',
      error: restoreFile.wrong ? BackupStrings.wrongPassphrase : null,
      action: 'Open',
    );
    if (passphrase == null) return;
    restoreFile = await backup.inspect(file, passphrase: passphrase);
  }
  if (!context.mounted) return;
  switch (restoreFile) {
    case LockedFile():
      return;
    case final RefusedFile refused:
      await tell(context, title: _cantRestore, message: _refused(refused.refusal));
    case UnreadableFile(:final cause):
      await tell(context, title: _cantRestore, message: BackupStrings.failed(cause));
    case final BackupFile described:
      if (!await _confirmRestore(context, described) || !context.mounted) return;
      // A recovery key typed for the file becomes this phone's once merged, when it has
      // none: its text is kept only shortly after an unlock.
      if (passphrase != null && (!await unlockedToKeep(device, 'Restore a backup') || !context.mounted)) return;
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
        title: restored is Restored ? 'Restored' : _cantRestore,
        message: switch (restored) {
          Restored(:final report) => BackupStrings.report(report),
          RestoreRefused(file: RefusedFile(:final refusal)) => _refused(refusal),
          RestoreRefused(file: UnreadableFile(:final cause)) => BackupStrings.failed(cause),
          // Opened a moment ago with the same key: it changed meanwhile.
          RestoreRefused() => BackupStrings.failed(Cause.unreadable),
        },
      );
  }
}

/// Why a file isn't a backup this app restores.
String _refused(BackupRefusal refusal) => switch (refusal) {
  BackupRefusal.notABackup => 'This isn\'t a Light View backup.',
  BackupRefusal.madeByNewer => 'This backup was made by a newer version of Light View. Update the app first.',
  BackupRefusal.madeBefore050 => 'This backup was made by Light View 0.4 or earlier, which this version doesn\'t read.',
  BackupRefusal.damaged => 'This backup is damaged.',
  BackupRefusal.incomplete => 'This backup is incomplete: its choices are missing.',
};

/// Describes [file] and asks before merging it.
Future<bool> _confirmRestore(BuildContext context, BackupFile file) => confirm(
  context,
  title: 'Restore this backup?',
  message: [
    BackupStrings.describe(file),
    if (file.folders.isNotEmpty) BackupStrings.folders(file.folders),
    BackupStrings.merges(file.level),
  ].join('\n\n'),
  action: BackupStrings.restore,
);

/// Follows one backup: progress, then closes once with how it ended when it was saved or
/// needs a passphrase, or shows why it failed with Close. Subscribes once, so a rebuild never starts another backup.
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
        if (event case BackupSaved() || BackupNeedsPassphrase()) {
          unawaited(_subscription.cancel());
          if (mounted) Navigator.pop(context, event);
        } else {
          setState(() => _last = event);
        }
      },
      onError: (Object _) => setState(() => _last = const BackupFailed(Cause.unknown)),
      onDone: () {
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
      title: const Text('Backup failed'),
      content: Text(BackupStrings.failed(cause)),
      actions: [TextButton(onPressed: () => Navigator.pop(context), child: const Text('Close'))],
    ),
    BackupWriting(:final done, :final total) && final last when total > 0 => ProgressDialog(
      title: 'Backing up…',
      fraction: done / total,
      line: BackupStrings.progress(last),
    ),
    _ => const ProgressDialog(title: 'Backing up…'),
  };
}

/// Shows a restore being merged: bytes of the file read, as the engine pushes them, and
/// closes itself once merging ends, whatever its outcome (the page then says it).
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
    // Only closes: restoreFromFile awaits the outcome, a failure included, and says it.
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
    return ProgressDialog(
      title: 'Restoring…',
      fraction: last != null && last.total > 0 ? last.read / last.total : null,
      line: last == null ? 'Reading the backup' : BackupStrings.restoringProgress(last.read, last.total),
    );
  }
}
