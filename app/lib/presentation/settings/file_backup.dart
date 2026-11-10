// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../infrastructure/engine/clients.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';

// Backup › To a file: saving a backup file and restoring one. Both
// ask for the credential first, as the files hold hidden items; a phone with no screen
// lock proceeds.

/// Saves a backup file: the level and whether it is encrypted picked in a sheet (a
/// passphrase made first when an encrypted one needs it), its progress, then where it went.
Future<void> backUpToFile(
  BuildContext context,
  DeviceClient device,
  BackupClient backup,
  Map<BackupLevel, int> sizes,
) async {
  if (!await unlocked(device, BackupStrings.backupReason) || !context.mounted) return;
  final choice = await showSheet<({BackupLevel level, bool encrypt})>(
    context,
    builder: (context) => _LevelSheet(sizes: sizes),
  );
  if (choice == null || !context.mounted) return;
  // The passphrase is set up only when it is needed: for the first encrypted backup.
  if (choice.encrypt &&
      !await backup.hasPassphrase() &&
      !(context.mounted && await makePassphrase(context, device: device, backup: backup))) {
    return;
  }
  if (!context.mounted) return;
  final saved = await showDialog<String>(
    context: context,
    barrierDismissible: false,
    // Back would leave the backup running unseen; it ends on its own, saved or failed.
    builder: (_) => PopScope(
      canPop: false,
      child: _BackupDialog(events: backup.backUp(choice.level, encrypt: choice.encrypt)),
    ),
  );
  if (saved != null && context.mounted) showToast(context, BackupStrings.saved(saved));
}

/// Restores, and says what went wrong when something unexpected did, rather than nothing.
Future<void> restoreFromFile(BuildContext context, DeviceClient device, BackupClient backup) async {
  try {
    await _restoreFile(context, device, backup);
  } on Exception catch (e) {
    if (context.mounted) await tell(context, title: BackupStrings.restore, message: BackupStrings.unexpected('$e'));
  }
}

Future<void> _restoreFile(BuildContext context, DeviceClient device, BackupClient backup) async {
  if (!await unlocked(device, BackupStrings.restoreReason)) return;
  final picked = await backup.pickRestoreFile();
  if (picked is! Done<PickedFile>) {
    if (picked case Failed(:final cause) when context.mounted) {
      await tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause));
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
      title: restoreFile.wrong ? BackupStrings.wrongPassphrase : BackupStrings.lockedBackup,
      action: BackupStrings.open,
    );
    if (passphrase == null) return;
    restoreFile = await backup.inspect(file, passphrase: passphrase);
  }
  if (!context.mounted) return;
  switch (restoreFile) {
    case LockedFile():
      return;
    case UnusableFile(:final reason, :final cause):
      await tell(context, title: BackupStrings.restore, message: reason ?? BackupStrings.failed(cause));
    case final BackupFile described:
      if (!await _confirmRestore(context, described) || !context.mounted) return;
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
      await switch (restored) {
        Done(:final value) => tell(context, title: BackupStrings.restored, message: BackupStrings.report(value)),
        Failed(:final cause) => tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause)),
        Cancelled() => Future<void>.value(),
      };
  }
}

/// Describes [file] and asks before merging it.
Future<bool> _confirmRestore(BuildContext context, BackupFile file) => confirm(
  context,
  title: BackupStrings.restoreTitle,
  message: [
    BackupStrings.describe(file),
    if (file.folders.isNotEmpty) BackupStrings.folders(file.folders),
    BackupStrings.merges(file.level),
  ].join('\n\n'),
  action: BackupStrings.restore,
);

/// Chooses what a backup holds, each level with its size, and whether it is encrypted
/// (on by default); pops the choice.
class _LevelSheet extends StatefulWidget {
  const _LevelSheet({required this.sizes});

  final Map<BackupLevel, int> sizes;

  @override
  State<_LevelSheet> createState() => _LevelSheetState();
}

class _LevelSheetState extends State<_LevelSheet> {
  bool _encrypt = true;

  // Scrolls on a short screen, where a sheet takes at most about half its height. The
  // switch comes first: choosing a level starts the backup.
  @override
  Widget build(BuildContext context) => SingleChildScrollView(
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        SwitchListTile(
          value: _encrypt,
          onChanged: (on) => setState(() => _encrypt = on),
          title: const Text('Encrypt with your recovery key'),
          subtitle: const Text('Without it, anyone with the file can read your choices and hidden items.'),
        ),
        const Divider(),
        for (final level in BackupLevel.values)
          ListRow(
            title: BackupStrings.level(level),
            subtitle: BackupStrings.levelDetail(level, widget.sizes[level] ?? 0),
            onTap: () => Navigator.pop(context, (level: level, encrypt: _encrypt)),
          ),
      ],
    ),
  );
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
      actions: [TextButton(onPressed: () => Navigator.pop(context), child: const Text('Close'))],
    ),
    BackupWriting(:final done, :final total) && final last when total > 0 => _ProgressDialog(
      title: BackupStrings.backingUp,
      fraction: done / total,
      line: BackupStrings.progress(last),
    ),
    _ => const _ProgressDialog(title: BackupStrings.backingUp),
  };
}

/// Shows a restore being merged: bytes of the file read, as the engine pushes them, and
/// closes itself once merging ends, whatever its outcome (the page then says it).
class _RestoreDialog extends StatefulWidget {
  const _RestoreDialog({required this.merging, required this.progress});

  final Future<Outcome<RestoreReport>> merging;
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
    unawaited(
      widget.merging.whenComplete(() {
        if (mounted) Navigator.pop(context);
      }),
    );
  }

  @override
  void dispose() {
    unawaited(_progress.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = _last;
    return _ProgressDialog(
      title: BackupStrings.restoring,
      fraction: last != null && last.total > 0 ? last.read / last.total : null,
      line: last == null ? BackupStrings.readingBackup : BackupStrings.restoringProgress(last.read, last.total),
    );
  }
}

/// A backup or restore under way: [title], a progress line ([fraction] of it done, or
/// moving while unknown), and an optional [line] saying how far.
class _ProgressDialog extends StatelessWidget {
  const _ProgressDialog({required this.title, this.fraction, this.line});

  final String title;
  final double? fraction;
  final String? line;

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(title),
    content: Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      spacing: Space.s,
      children: [
        ProgressLine(value: fraction),
        if (line case final line?) Text(line),
      ],
    ),
  );
}
