// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'also_back_up_dialog.dart';
import 'backup_strings.dart';
import 'file_backup.dart';
import 'passphrase_flow.dart';
import 'sync_join.dart';

/// Settings › Library › Backup: the same choices on all the user's
/// devices through Google Drive, with its pushed status, Sync now (with Cancel while a run
/// goes) and what this device also backs up there; backup files; and a link to the
/// backup passphrase; and how much space Light View's data takes in Drive, with the
/// account's free space. Turning sync on, backing up and restoring ask for the credential
/// first, as they reach hidden items; a phone with no screen lock proceeds. Deleting Light
/// View's data in Drive (also offered when a passphrase asked for is forgotten) is the way
/// out when the passphrase is lost.
class BackupPage extends ConsumerStatefulWidget {
  const BackupPage({super.key});

  @override
  ConsumerState<BackupPage> createState() => _BackupPageState();
}

class _BackupPageState extends ConsumerState<BackupPage> {
  /// What the switch shows once turning on or off returned, until the pushed status
  /// agrees: turning on returns before the first sync, so the switch flips at once.
  bool? _switched;

  bool _toggling = false;

  bool _starting = false;

  @override
  Widget build(BuildContext context) {
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the Also back up dialog and the backup sheet have them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final status = ref.watch(syncStatusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final alsoBackUp = settings?.syncBackup;
    // Sync runs as stages of background work: the one running, and what they wait for.
    final library = ref.watch(statusProvider).value;
    final paused = settings != null && settings.pause is! Running;
    final progress = switch (library?.running) {
      final running? when running.stage.isSync => running,
      _ => null,
    };
    // Once the pushed status agrees, it alone decides again. Turned on and still joining in
    // the background (or waiting for the recovery key) shows as on.
    ref.listen(syncStatusProvider.select((s) => _switchedOn(s.value)), (_, on) {
      if (on == _switched) setState(() => _switched = null);
    });
    final on = _switched ?? _switchedOn(status) ?? false;
    return PageScaffold(
      title: 'Backup',
      body: ListView(
        children: [
          const GroupTitle('Google Drive', divider: false),
          SwitchListTile(
            value: on,
            onChanged: status == null || _toggling ? null : _toggle,
            title: const Text('Sync this device'),
            subtitle: const Text('Favorites, albums, archive and hidden items. Photos aren\'t uploaded.'),
          ),
          if (on && status != null) ...[
            // One row: tapping syncs, and its subtitle says when it last did, how a run goes or
            // why it waits. While paused it resumes instead: Sync now would only wait too.
            ListRow(
              icon: paused
                  ? Icons.play_arrow
                  : status.problem == null || progress != null
                  ? Icons.sync
                  : Icons.error_outline,
              title: paused ? 'Resume' : 'Sync now',
              subtitle: BackupStrings.syncState(status, library, paused: paused),
              onTap: paused
                  ? () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running()))
                  : progress == null && !_starting
                  ? _syncNow
                  : null,
              // While it runs, Cancel stops it; there is no pause, the next sync goes on from there.
              trailing: progress != null
                  ? TextButton(
                      onPressed: ref.read(syncClientProvider).cancelSync,
                      child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
                    )
                  : status.problem == SyncProblem.passphraseChanged
                  ? TextButton(onPressed: () => _join(askFirst: true), child: const Text('Enter new key'))
                  : status.needsKey
                  ? TextButton(onPressed: () => _join(askFirst: false), child: const Text('Enter key'))
                  : null,
            ),
            if (progress != null)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(value: progress.total > 0 ? progress.done / progress.total : null),
              ),
            if (alsoBackUp != null)
              ListRow(
                icon: Icons.cloud_upload_outlined,
                title: 'Also back up',
                subtitle: BackupStrings.alsoBackUp(alsoBackUp),
                onTap: () => chooseAlsoBackUp(context, ref),
              ),
            if (settings != null)
              ListRow(
                icon: Icons.schedule,
                title: 'How often',
                subtitle: _every(settings.backupEvery),
                onTap: () => _chooseEvery(settings.backupEvery),
              ),
            ListRow(icon: Icons.backup_outlined, title: 'Back up now', onTap: _backUpNow),
            ListRow(
              icon: Icons.history,
              title: 'Copies',
              trailing: const Icon(Icons.chevron_right),
              onTap: () => context.push(Routes.settingsCopies),
            ),
          ],
          ListRow(
            icon: Icons.devices_outlined,
            title: 'Synced devices',
            trailing: const Icon(Icons.chevron_right),
            onTap: () => context.push(Routes.settingsDevices),
          ),
          ListRow(
            icon: Icons.history,
            title: 'Sync activity',
            trailing: const Icon(Icons.chevron_right),
            onTap: () => context.push(Routes.settingsBackground),
          ),
          _driveSpace(ref.watch(driveSpaceProvider)),
          // Unless Drive is known to hold nothing: with no folder grant yet (a fresh install
          // whose recovery key is lost) it can't be known, and this is the way out.
          if (ref.watch(syncDriveDataProvider).value != false)
            ListRow(
              icon: Icons.delete_outline,
              title: 'Delete sync data in Drive',
              destructive: true,
              onTap: _deleteDriveData,
            ),
          const GroupTitle('To a file'),
          ListRow(icon: Icons.folder_outlined, title: 'Saved to', subtitle: folder),
          ListRow(
            icon: Icons.save_alt,
            title: 'Save to a file…',
            onTap: sizes == null ? null : () => backUpToFile(context, device, backup, sizes),
          ),
          ListRow(
            icon: Icons.restore,
            title: BackupStrings.restore,
            onTap: () => restoreFromFile(context, device, backup),
          ),
          const Divider(height: Space.xxl),
          ListRow(
            icon: Icons.key_outlined,
            title: BackupStrings.passphraseTitle,
            trailing: const Icon(Icons.chevron_right),
            onTap: () => context.push(Routes.settingsPassphrase),
          ),
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(
              'Backups never include photos, your sign-in or the crypt config.',
              style: TextStyle(color: context.palette.muted),
            ),
          ),
        ],
      ),
    );
  }

  /// One row: Light View's data in Drive and the account's free space; tapping shows what
  /// it holds. While Drive can't be asked, it says so.
  Widget _driveSpace(AsyncValue<DriveSpace?> asked) {
    final space = asked.value;
    return ListRow(
      icon: Icons.cloud_outlined,
      title: 'Space in Drive',
      subtitle: switch (asked) {
        AsyncData(value: final s?) => [
          '${formatBytes(s.total)} used',
          if (s.free case final free?) '${formatBytes(free)} free',
        ].join(' · '),
        AsyncData() || AsyncError() => 'Can\'t tell now',
        _ => null,
      },
      onTap: space == null ? null : () => _showSpace(space),
    );
  }

  /// What Light View's data in Drive holds, part by part when this device can tell them apart.
  Future<void> _showSpace(DriveSpace s) {
    final parts = [
      ('Favorites, albums and folders', s.choices),
      ('Photo details', s.details),
      ('Previews', s.previews),
      ('Copies', s.copies),
    ].where((p) => p.$2 > 0).toList();
    final muted = TextStyle(color: context.palette.muted);
    Widget line(String label, int bytes, {TextStyle? style}) => Row(
      children: [
        Expanded(child: Text(label, style: style)),
        Text(formatBytes(bytes), style: style),
      ],
    );
    return showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Space in Drive'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.s,
          children: [
            for (final (label, bytes) in parts) line(label, bytes, style: muted),
            line('Light View', s.total),
            if (s.free case final free?) line('Free in Drive', free),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: Text(MaterialLocalizations.of(context).okButtonLabel),
          ),
        ],
      ),
    );
  }

  static String _every(BackupEvery e) => switch (e) {
    BackupEvery.daily => 'Daily',
    BackupEvery.weekly => 'Weekly',
  };

  /// Asks how often a copy is saved to Drive, and keeps the answer.
  Future<void> _chooseEvery(BackupEvery current) async {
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
              for (final e in BackupEvery.values) RadioListTile(value: e, toggleable: true, title: Text(_every(e))),
            ],
          ),
        ),
      ),
    );
    if (every != null && every != current) {
      await ref.read(settingsClientProvider).updateSettings(SetBackupEvery(every));
    }
  }

  /// Asks for a copy in Drive now; the Sync now row then shows it going.
  Future<void> _backUpNow() async {
    await ref.read(syncClientProvider).backUpNow();
    if (mounted) showToast(context, 'Backing up');
  }

  Future<void> _toggle(bool turnOn) async {
    setState(() => _toggling = true);
    try {
      await (turnOn ? _turnOn() : _turnOff());
    } finally {
      if (mounted) setState(() => _toggling = false);
    }
  }

  /// Asks for a run now; its progress then comes with the pushed status.
  Future<void> _syncNow() async {
    setState(() => _starting = true);
    try {
      await ref.read(syncClientProvider).syncNow();
    } on PlatformException {
      if (mounted) showToast(context, 'Couldn\'t sync now', kind: ToastKind.error);
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  /// The credential, then what is kept in Drive and what isn't, then what this device also
  /// backs up there, then joining or starting.
  Future<void> _turnOn() async {
    if (!await unlocked(ref.read(deviceClientProvider), 'Sync this device') ||
        !mounted ||
        !await confirm(
          context,
          title: 'Sync this device?',
          message:
              'Favorites, albums, archive and hidden items are kept encrypted in a private folder in your Google '
              'Drive. Photos aren\'t uploaded.',
          action: 'Turn on',
        ) ||
        !mounted ||
        await chooseAlsoBackUp(context, ref) == null) {
      return;
    }
    await _join(askFirst: false);
  }

  /// Joins the library's data in Drive, or starts it ([joinSync]); [askFirst] asks for the
  /// library's passphrase first, as it was changed on another device.
  Future<void> _join({required bool askFirst}) async {
    final joined = await joinSync(context, ref, askFirst: askFirst);
    if (!mounted) return;
    switch (joined) {
      case Joined.on:
        _show(on: true);
        showToast(context, askFirst ? 'Recovery key updated' : 'Sync is on');
        if (!askFirst) await _offerKnownPassphrase();
      case Joined.forgot:
        await _forgot();
      case Joined.stopped:
        break;
    }
  }

  /// The passphrase asked for is forgotten: it can't be recovered, so the way out is to
  /// delete Light View's data in Drive, then turn on again with a new passphrase.
  Future<void> _forgot() async {
    if (!await confirm(
          context,
          title: 'Forgot your recovery key?',
          message: 'It can\'t be recovered. Delete the sync data in Drive to start again with a new key.',
          action: 'Continue',
        ) ||
        !await _deleteDriveData() ||
        !mounted ||
        !await confirm(
          context,
          title: 'Turn on sync again?',
          message: 'A new recovery key will be made.',
          action: 'Turn on',
        ) ||
        !mounted ||
        !await makePassphrase(
          context,
          device: ref.read(deviceClientProvider),
          backup: ref.read(backupClientProvider),
        )) {
      return;
    }
    // With no library in Drive, turning on starts it with the passphrase just made.
    await _join(askFirst: false);
  }

  /// The credential, then what is deleted and what isn't, then deleting; asked to try again
  /// while it stops part-way. True once deleted, and sync is off here.
  Future<bool> _deleteDriveData() async {
    if (!await unlocked(ref.read(deviceClientProvider), 'Delete sync data in Drive') ||
        !mounted ||
        !await confirm(
          context,
          title: 'Delete sync data in Drive?',
          message:
              'Removes Light View\'s sync data from your Drive and turns off sync. Your choices on this device stay.',
          action: 'Delete',
          destructive: true,
        )) {
      return false;
    }
    while (true) {
      final outcome = await ref.read(syncClientProvider).deleteDriveData();
      if (!mounted) return false;
      switch (outcome) {
        case DriveDataDeleted():
          _show(on: false);
          ref.invalidate(syncDriveDataProvider);
          showToast(context, 'Sync data deleted', kind: ToastKind.success);
          return true;
        case DeleteDriveDataCancelled():
          return false;
        case DeleteDriveDataFailed(:final problem):
          if (!await confirm(
                context,
                title: 'Couldn\'t delete all sync data',
                message: BackupStrings.syncProblem(problem),
                action: CommonStrings.tryAgain,
              ) ||
              !mounted) {
            return false;
          }
      }
    }
  }

  /// Offers a new passphrase when this phone joined with a key kept from before, whose
  /// passphrase it never knew; sync is on either way.
  Future<void> _offerKnownPassphrase() async {
    final backup = ref.read(backupClientProvider);
    if (await backup.passphraseKnown() || !mounted) return;
    if (await confirm(
          context,
          title: 'Make a new recovery key?',
          message: 'This device can\'t show the current one. Your other devices keep syncing.',
          action: BackupStrings.makeNew,
        ) &&
        mounted) {
      await makePassphrase(context, device: ref.read(deviceClientProvider), backup: backup);
    }
  }

  Future<void> _turnOff() async {
    if (!await confirm(
          context,
          title: 'Stop syncing this device?',
          message: 'Your choices stay on this device and in Drive.',
          action: 'Turn off',
        ) ||
        !mounted) {
      return;
    }
    await ref.read(syncClientProvider).turnOff();
    if (mounted) _show(on: false);
  }

  void _show({required bool on}) =>
      setState(() => _switched = _switchedOn(ref.read(syncStatusProvider).value) == on ? null : on);
}

bool? _switchedOn(SyncStatus? s) => s == null ? null : s.on || s.unlocking || s.needsKey;
