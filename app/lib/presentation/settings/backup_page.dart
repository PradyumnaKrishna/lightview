// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../infrastructure/engine/clients.dart';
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
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the sheet has them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    return PageScaffold(
      title: 'Backup and restore',
      body: ListView(
        children: [
          ListRow(icon: Icons.folder_outlined, title: 'Saved to', subtitle: folder),
          const Divider(),
          ListRow(
            icon: Icons.backup_outlined,
            title: 'Back up now',
            onTap: sizes == null ? null : () => _backUp(context, device, backup, sizes),
          ),
          ListRow(
            icon: Icons.restore,
            title: BackupStrings.restore,
            subtitle: 'From Light View or the previous app',
            onTap: () => _restore(context, device, backup),
          ),
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(
              'Photos are never copied, and backups stay on this phone until you move them. '
              'The files list hidden items. Sign-in and the crypt config aren\'t included.',
              style: TextStyle(color: context.palette.muted),
            ),
          ),
        ],
      ),
    );
  }

  /// The credential, unless the phone has no screen lock.
  static Future<bool> _unlocked(DeviceClient device, String reason) async =>
      await device.authenticate(reason) != AuthOutcome.failed;

  Future<void> _backUp(
    BuildContext context,
    DeviceClient device,
    BackupClient backup,
    Map<BackupKind, int> sizes,
  ) async {
    if (!await _unlocked(device, 'Back up your library') || !context.mounted) return;
    if (!await backup.hasPassphrase() && !(context.mounted && await _setPassphrase(context, device, backup))) return;
    if (!context.mounted) return;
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
      // Back would leave the backup running unseen; it ends on its own, saved or failed.
      builder: (_) => PopScope(canPop: false, child: _BackupDialog(events: backup.backUp(kind))),
    );
    if (saved != null && context.mounted) showToast(context, BackupStrings.saved(saved));
  }

  /// Restores, and says what went wrong when something unexpected did, rather than nothing.
  Future<void> _restore(BuildContext context, DeviceClient device, BackupClient backup) async {
    try {
      await _restoreFile(context, device, backup);
    } on Exception catch (e) {
      if (context.mounted) await tell(context, title: BackupStrings.restore, message: BackupStrings.unexpected('$e'));
    }
  }

  Future<void> _restoreFile(BuildContext context, DeviceClient device, BackupClient backup) async {
    if (!await _unlocked(device, 'Restore a backup')) return;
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
    // Made on another phone: its passphrase opens it, asked until right or cancelled.
    while (restoreFile is LockedFile) {
      if (!context.mounted) return;
      passphrase = await askText(
        context,
        title: restoreFile.wrong
            ? 'That passphrase doesn\'t open this file. Try again.'
            : 'This file was made by another install of Light View. Enter its passphrase.',
        action: 'Open',
        label: BackupStrings.passphrase,
        keyboardType: TextInputType.number,
        inputFormatters: [FilteringTextInputFormatter.digitsOnly],
      );
      if (passphrase == null) return;
      restoreFile = await backup.inspect(file, passphrase: passphrase);
    }
    if (!context.mounted) return;
    switch (restoreFile) {
      case LockedFile():
        return;
      case ChoicesFile():
        final message = switch (await backup.importChoices(file, passphrase: passphrase)) {
          Done(:final value) => BackupStrings.report(value),
          Failed(:final cause) => BackupStrings.failed(cause),
          Cancelled() => null,
        };
        if (message != null && context.mounted) await tell(context, title: 'Choices imported', message: message);
      case final FullBackup full:
        if (!await _confirmReplace(context, full) || !context.mounted) return;
        final staging = backup.stageRestore(file, passphrase: passphrase);
        // The file is read and unpacked meanwhile: minutes for a large backup, so show it.
        await showDialog<void>(
          context: context,
          barrierDismissible: false,
          builder: (_) => PopScope(
            canPop: false,
            child: _RestoreDialog(staging: staging, progress: backup.restoreProgress),
          ),
        );
        final staged = await staging;
        if (!context.mounted) return;
        if (staged case Failed(:final cause)) {
          return tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause));
        }
        final restart = await showDialog<bool>(
          context: context,
          barrierDismissible: false,
          // Staged, the restore replaces the choices at the next start: choices made
          // meanwhile would be lost, so only Restart leaves this dialog.
          builder: (context) => PopScope(
            canPop: false,
            child: AlertDialog(
              title: const Text('Restart to finish'),
              content: const Text('Light View restarts to load the restored library.'),
              actions: [FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Restart'))],
            ),
          ),
        );
        if (restart ?? false) await device.restart();
      case UnusableFile(:final damaged):
        await tell(
          context,
          title: BackupStrings.restore,
          message: damaged ? BackupStrings.damaged : 'This isn\'t a Light View backup or choices file.',
        );
    }
  }

  /// A new passphrase shown once, typed back before it is kept.
  static Future<bool> _setPassphrase(BuildContext context, DeviceClient device, BackupClient backup) async {
    final passphrase = await backup.newPassphrase();
    if (!context.mounted) return false;
    // Out of screenshots and the recent apps list while the passphrase shows or is typed.
    await device.setSecureScreen(on: true);
    try {
      return context.mounted && await _showPassphrase(context, device, backup, passphrase);
    } finally {
      await device.setSecureScreen(on: false);
    }
  }

  static Future<bool> _showPassphrase(
    BuildContext context,
    DeviceClient device,
    BackupClient backup,
    String passphrase,
  ) async {
    final noted = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (context) => AlertDialog(
        title: const Text('Your backup passphrase'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.m,
          children: [
            const Text(
              'Backups and choices exports are encrypted with this passphrase. Write it down and keep it safe: '
              'restoring after a reinstall or on another phone needs it, and nobody can recover it for you.',
            ),
            // In groups of five digits, as written down; not selectable,
            // so it never reaches the clipboard.
            Text(
              passphrase.replaceAllMapped(RegExp(r'(\d{5})(?=\d)'), (m) => '${m[1]} '),
              style: Theme.of(context).textTheme.titleLarge,
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await device.copySecret(passphrase);
              if (context.mounted) showToast(context, 'Copied; cleared from the clipboard in a minute');
            },
            child: const Text('Copy'),
          ),
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Not now')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('I wrote it down')),
        ],
      ),
    );
    if (!(noted ?? false) || !context.mounted) return false;
    final typed = await askText(
      context,
      title: 'Type the passphrase',
      action: 'Done',
      label: BackupStrings.passphrase,
      keyboardType: TextInputType.number,
      inputFormatters: [FilteringTextInputFormatter.digitsOnly],
      valid: (text) => text == passphrase,
    );
    if (typed == null) return false;
    await backup.setPassphrase(passphrase);
    return true;
  }

  /// A backup of other folders says which, and asks.
  Future<bool> _confirmReplace(BuildContext context, FullBackup backup) async =>
      await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Replace this phone\'s library?'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.s,
            children: [
              Text(BackupStrings.full(backup)),
              ...switch (backup.match) {
                FolderMatch.same => const [],
                FolderMatch.different => [
                  const Text('This backup is of other library folders:'),
                  for (final f in backup.folders) Text('· $f'),
                ],
                FolderMatch.unknown => const [
                  Text('This backup doesn\'t say which library folders it holds; it replaces this phone\'s.'),
                ],
              },
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
            FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Replace')),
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
      title: const Text('Backup failed'),
      content: Text(BackupStrings.failed(cause)),
      actions: [TextButton(onPressed: () => Navigator.pop(context), child: const Text('Close'))],
    ),
    final last => AlertDialog(
      title: const Text('Backing up…'),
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

/// Shows a restore being staged: bytes of the file read, polled twice a second, and
/// closes itself once staging ends, whatever its outcome (the page then says it).
class _RestoreDialog extends StatefulWidget {
  const _RestoreDialog({required this.staging, required this.progress});

  final Future<Outcome<void>> staging;
  final Future<({int read, int total})?> Function() progress;

  @override
  State<_RestoreDialog> createState() => _RestoreDialogState();
}

class _RestoreDialogState extends State<_RestoreDialog> {
  ({int read, int total})? _last;
  Timer? _poll;

  @override
  void initState() {
    super.initState();
    _poll = Timer.periodic(const Duration(milliseconds: 500), (_) async {
      final now = await widget.progress();
      if (mounted && now != null) setState(() => _last = now);
    });
    unawaited(
      widget.staging.whenComplete(() {
        if (mounted) Navigator.pop(context);
      }),
    );
  }

  @override
  void dispose() {
    _poll?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = _last;
    final fraction = last != null && last.total > 0 ? last.read / last.total : null;
    return AlertDialog(
      title: const Text(BackupStrings.restoring),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.s,
        children: [
          ProgressLine(value: fraction),
          Text(last == null ? 'Reading the backup' : BackupStrings.restoringProgress(last.read, last.total)),
        ],
      ),
    );
  }
}
