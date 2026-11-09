// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/sync.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'backup_strings.dart';

/// Settings › Backup and restore: keeping this phone in step through
/// Drive, then backups to a file. Turning sync on, backing up and restoring ask for the
/// credential first, as they reach hidden items; a phone with no screen lock proceeds.
class BackupPage extends ConsumerWidget {
  const BackupPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    final sync = ref.read(syncClientProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the sheet has them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final syncStatus = ref.watch(syncStatusProvider).value;
    return PageScaffold(
      title: 'Backup and restore',
      body: ListView(
        children: [
          const GroupTitle('On Drive', divider: false),
          SwitchListTile(
            value: syncStatus?.on ?? false,
            onChanged: syncStatus == null
                ? null
                : (on) => on ? _turnOn(context, ref, device, backup, sync) : _turnOff(context, ref, sync),
            title: const Text(BackupStrings.keepInStep),
            subtitle: const Text(BackupStrings.keepInStepDetail),
          ),
          if (syncStatus != null && syncStatus.on) ...[
            ListRow(
              icon: syncStatus.problem == null ? Icons.cloud_done_outlined : Icons.error_outline,
              title: BackupStrings.syncState(syncStatus),
            ),
            ListRow(icon: Icons.sync, title: 'Sync now', onTap: () => _syncNow(context, ref, sync)),
          ],
          ListRow(
            icon: Icons.devices_outlined,
            title: 'Devices',
            trailing: const Icon(Icons.chevron_right),
            onTap: () => showSheet<void>(context, builder: (_) => const _DevicesSheet()),
          ),
          const GroupTitle('To a file'),
          ListRow(icon: Icons.folder_outlined, title: 'Saved to', subtitle: folder),
          ListRow(
            icon: Icons.backup_outlined,
            title: 'Back up now',
            onTap: sizes == null ? null : () => _backUp(context, device, backup, sizes),
          ),
          ListRow(
            icon: Icons.restore,
            title: BackupStrings.restore,
            subtitle: 'Merges a Light View backup into this phone',
            onTap: () => _restore(context, device, backup),
          ),
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(
              'Photos are never copied, and backup files stay on this phone until you move them. '
              'The files list hidden items. Sign-in and the crypt config aren\'t included.',
              style: TextStyle(color: context.palette.muted),
            ),
          ),
        ],
      ),
    );
  }

  /// Joins the library's data on Drive, or starts it: with this phone's passphrase, a new
  /// one shown once when there is none, or the library's, asked until right or cancelled.
  Future<void> _turnOn(
    BuildContext context,
    WidgetRef ref,
    DeviceClient device,
    BackupClient backup,
    SyncClient sync,
  ) async {
    if (!await _unlocked(device, 'Keep this phone in step') || !context.mounted) return;
    String? passphrase;
    var passphraseSet = false;
    while (true) {
      final outcome = await sync.turnOn(passphrase: passphrase);
      if (!context.mounted) return;
      switch (outcome) {
        case TurnedOn(:final created):
          ref.invalidate(syncStatusProvider);
          showToast(context, BackupStrings.turnedOn(created: created));
          return;
        case TurnOnCancelled():
          return;
        case TurnOnFailed(:final reason, :final problem):
          await tell(context, title: BackupStrings.keepInStep, message: reason ?? BackupStrings.syncProblem(problem));
          return;
        // Asked again after a passphrase was set would loop; the engine is not expected to.
        case TurnOnNeedsPassphrase(libraryExists: false) when passphraseSet:
          await tell(context, title: BackupStrings.keepInStep, message: BackupStrings.syncProblem(SyncProblem.unknown));
          return;
        case TurnOnNeedsPassphrase(libraryExists: false):
          if (!await _setPassphrase(context, device, backup)) return;
          passphraseSet = true;
        case TurnOnNeedsPassphrase() || TurnOnWrongPassphrase():
          passphrase = await _askLibraryPassphrase(context, wrong: outcome is TurnOnWrongPassphrase);
          if (passphrase == null) return;
      }
      if (!context.mounted) return;
    }
  }

  /// The passphrase of the library's data on Drive, set on another device; null when cancelled.
  static Future<String?> _askLibraryPassphrase(BuildContext context, {required bool wrong}) => askText(
    context,
    title: wrong
        ? 'That passphrase doesn\'t open your choices on Drive. Try again.'
        : 'Your choices are already kept on Drive by another device. Enter its backup passphrase.',
    action: 'Join',
    label: BackupStrings.passphrase,
    keyboardType: TextInputType.number,
    inputFormatters: [FilteringTextInputFormatter.digitsOnly],
  );

  Future<void> _turnOff(BuildContext context, WidgetRef ref, SyncClient sync) async {
    if (!await confirm(
          context,
          title: 'Stop keeping this phone in step?',
          message: 'Your choices stay on this phone and on Drive.',
          action: 'Turn off',
        ) ||
        !context.mounted) {
      return;
    }
    await sync.turnOff();
    ref.invalidate(syncStatusProvider);
  }

  Future<void> _syncNow(BuildContext context, WidgetRef ref, SyncClient sync) async {
    final status = await sync.syncNow();
    ref.invalidate(syncStatusProvider);
    if (context.mounted) showToast(context, BackupStrings.syncState(status));
  }

  /// The credential, unless the phone has no screen lock.
  static Future<bool> _unlocked(DeviceClient device, String reason) async =>
      await device.authenticate(reason) != AuthOutcome.failed;

  Future<void> _backUp(
    BuildContext context,
    DeviceClient device,
    BackupClient backup,
    Map<BackupLevel, int> sizes,
  ) async {
    if (!await _unlocked(device, 'Back up your library') || !context.mounted) return;
    final choice = await showSheet<({BackupLevel level, bool encrypt})>(
      context,
      builder: (context) => _LevelSheet(sizes: sizes),
    );
    if (choice == null || !context.mounted) return;
    // The passphrase is set up only when it is needed: for the first encrypted backup.
    if (choice.encrypt &&
        !await backup.hasPassphrase() &&
        !(context.mounted && await _setPassphrase(context, device, backup))) {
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
      case UnusableFile(:final reason, :final cause):
        await tell(context, title: BackupStrings.restore, message: reason ?? BackupStrings.failed(cause));
      case final BackupFile described:
        if (!await _confirmRestore(context, described) || !context.mounted) return;
        final merging = backup.restore(file, passphrase: passphrase);
        // The file is read and merged meanwhile: minutes for a large backup, so show it.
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
          Done(:final value) => tell(context, title: 'Restored', message: BackupStrings.report(value)),
          Failed(:final cause) => tell(context, title: BackupStrings.restore, message: BackupStrings.failed(cause)),
          Cancelled() => Future<void>.value(),
        };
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
              'Encrypted backups and your choices on Drive use this passphrase. Write it down and keep it safe: '
              'restoring after a reinstall, or keeping another phone in step, needs it, '
              'and nobody can recover it for you.',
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

  /// Describes [file] and asks before merging it.
  Future<bool> _confirmRestore(BuildContext context, BackupFile file) async =>
      await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Restore this backup?'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.s,
            children: [
              Text(BackupStrings.describe(file)),
              if (file.folders.isNotEmpty) ...[
                const Text('Of the library folders:'),
                for (final f in file.folders) Text('· $f'),
              ],
              Text(BackupStrings.merges(file.level)),
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
            FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text(BackupStrings.restore)),
          ],
        ),
      ) ??
      false;
}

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
          title: const Text('Encrypt with your passphrase'),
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
          ProgressLine(value: last is BackupWriting && last.total > 0 ? last.done / last.total : null),
          if (last is BackupWriting && last.total > 0) Text(BackupStrings.progress(last)),
        ],
      ),
    ),
  };
}

/// Shows a restore being merged: bytes of the file read, polled twice a second, and
/// closes itself once merging ends, whatever its outcome (the page then says it).
class _RestoreDialog extends StatefulWidget {
  const _RestoreDialog({required this.merging, required this.progress});

  final Future<Outcome<RestoreReport>> merging;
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
      widget.merging.whenComplete(() {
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

/// The library's devices, as Drive lists them: name, when each last synced, and this phone marked.
class _DevicesSheet extends ConsumerWidget {
  const _DevicesSheet();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final devices = ref.watch(syncDevicesProvider);
    return AsyncBody(
      values: [devices],
      errorTitle: CommonStrings.loadFailed,
      retryLabel: CommonStrings.tryAgain,
      onRetry: () => ref.invalidate(syncDevicesProvider),
      builder: (context) => ListView(
        shrinkWrap: true,
        children: [
          const GroupTitle('Devices', divider: false),
          if (devices.requireValue.isEmpty)
            const ListRow(title: 'Drive can\'t be reached right now')
          else
            for (final d in devices.requireValue)
              ListRow(
                icon: Icons.smartphone_outlined,
                title: d.name,
                subtitle: BackupStrings.lastSynced(d.lastSynced),
                trailing: d.thisDevice ? const Text('This phone') : null,
              ),
        ],
      ),
    );
  }
}
