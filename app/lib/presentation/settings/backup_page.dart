// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_strings.dart';
import 'also_back_up_dialog.dart';
import 'backup_strings.dart';
import 'file_backup.dart';
import 'passphrase_flow.dart';
import 'sync_join.dart';

/// Settings › Library › Backup: albums and favorites the same on all the user's
/// devices through Google Drive, with its pushed status, Update now (with Cancel while a run
/// goes), what this device's backups include and a link to the backups in Drive; how much
/// space Light View's data takes in Drive, with the account's free space; backup files;
/// and the recovery key. Turning sync on, backing up and restoring ask for the credential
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

  /// Update now was tapped and the engine has not answered: no second run is asked for.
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
          const GroupTitle('On Drive', divider: false),
          SwitchRow(
            value: on,
            onChanged: status == null || _toggling ? null : _toggle,
            title: 'Back up to Drive',
            subtitle: 'Albums and favorites, the same on all your devices. Photos aren\'t uploaded.',
          ),
          if (on && status != null) ...[
            // One row: tapping updates, and its subtitle says when it last did, how a run goes or
            // why it waits. While paused it resumes instead: Update now would only wait too.
            ListRow(
              icon: paused
                  ? Icons.play_arrow
                  : status.problem == null || progress != null
                  ? Icons.sync
                  : Icons.error_outline,
              title: paused ? 'Resume' : 'Update now',
              subtitle: BackupStrings.syncState(status, library, paused: paused),
              onTap: paused
                  ? () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running()))
                  : progress == null && !_starting
                  ? _syncNow
                  : null,
              // While it runs, Cancel stops it; there is no pause, the next sync goes on from there.
              trailing: progress != null
                  ? AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: ref.read(syncClientProvider).cancelSync,
                      label: MaterialLocalizations.of(context).cancelButtonLabel,
                    )
                  : status.problem == SyncProblem.passphraseChanged
                  ? AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _join(askFirst: true),
                      label: 'Enter new key',
                    )
                  : status.needsKey
                  ? AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _join(askFirst: false),
                      label: 'Enter key',
                    )
                  : null,
            ),
            if (progress != null)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(value: progress.total > 0 ? progress.done / progress.total : null),
              ),
            if (alsoBackUp != null)
              ListRow(
                title: 'Includes',
                subtitle: BackupStrings.level(alsoBackUp),
                onTap: () => chooseAlsoBackUp(context, ref),
              ),
            ListRow(
              title: 'Backups in Drive',
              subtitle: _copies(settings?.backupEvery, ref.watch(syncCopiesProvider).value),
              onTap: () => context.push(Routes.settingsCopies),
            ),
          ],
          _driveSpace(ref.watch(driveSpaceProvider)),
          const GroupTitle('To a file'),
          ListRow(
            title: 'Save to a file…',
            subtitle: folder,
            onTap: sizes == null ? null : () => backUpToFile(context, device, backup, sizes),
          ),
          ListRow(title: BackupStrings.restore, onTap: () => restoreFromFile(context, device, backup)),
          const _RecoveryKey(),
          // Unless Drive is known to hold nothing: with no folder grant yet (a fresh install
          // whose recovery key is lost) it can't be known, and this is the way out.
          if (ref.watch(syncDriveDataProvider).value != false) ...[
            const Divider(height: Space.xxl),
            ListRow(title: 'Delete Light View data in Drive', destructive: true, onTap: _deleteDriveData),
          ],
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(
              'Backups never hold photos, your sign-in or the crypt config.',
              style: context.textStyles.muted,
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
      ('Backups', s.copies),
    ].where((p) => p.$2 > 0).toList();
    final muted = context.textStyles.muted;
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

  /// Under Backups in Drive: how often one is saved, and when the newest was.
  static String? _copies(BackupEvery? every, List<SyncCopy>? copies) {
    final latest = copies?.firstOrNull?.at;
    final parts = [if (every != null) BackupStrings.every(every), if (latest != null) 'latest ${formatWhen(latest)}'];
    return parts.isEmpty ? null : parts.join(' · ');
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
      if (mounted) showToast(context, 'Couldn\'t start now', kind: ToastKind.error);
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  /// The credential, then what is kept in Drive and what isn't, then what this device also
  /// backs up there, then joining or starting.
  Future<void> _turnOn() async {
    if (!await unlocked(ref.read(deviceClientProvider), 'Back up to Drive') ||
        !mounted ||
        !await confirm(
          context,
          title: 'Back up to Drive?',
          message:
              'Favorites, albums, archive and hidden are kept encrypted in a private folder in your Drive, and your '
              'other devices get them. Photos aren\'t uploaded.',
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
        showToast(context, askFirst ? 'Recovery key updated' : 'Backup is on');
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
          message: 'It can\'t be recovered. Delete Light View data in Drive to start again with a new key.',
          action: 'Continue',
        ) ||
        !await _deleteDriveData() ||
        !mounted ||
        !await confirm(
          context,
          title: 'Turn on backup again?',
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
    if (!await unlocked(ref.read(deviceClientProvider), 'Delete Light View data in Drive') ||
        !mounted ||
        !await confirm(
          context,
          title: 'Delete Light View data in Drive?',
          message: 'Deletes every backup in Drive and turns off backup here. Albums and favorites on this device stay.',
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
          showToast(context, 'Deleted', kind: ToastKind.success);
          return true;
        case DeleteDriveDataCancelled():
          return false;
        case DeleteDriveDataFailed(:final problem):
          if (!await confirm(
                context,
                title: 'Couldn\'t delete everything',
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
          message: 'This device can\'t show the current one. Your other devices aren\'t affected.',
          action: _makeNew,
        ) &&
        mounted) {
      await makePassphrase(context, device: ref.read(deviceClientProvider), backup: backup);
    }
  }

  Future<void> _turnOff() async {
    if (!await confirm(
          context,
          title: 'Turn off backup here?',
          message: 'Albums and favorites stay here and in Drive.',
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

// Offered when this device joined with a key whose recovery key it never knew, and in the
// recovery key's group while this device can't show the current one.
const _makeNew = 'Make a new recovery key';

/// Backup's recovery key group: showing it in a dialog after the credential (out of
/// screenshots while it shows) and changing it, or making one when there is none or this
/// phone doesn't know its own. Nothing shows until its state is known.
class _RecoveryKey extends ConsumerStatefulWidget {
  const _RecoveryKey();

  @override
  ConsumerState<_RecoveryKey> createState() => _RecoveryKeyState();
}

class _RecoveryKeyState extends ConsumerState<_RecoveryKey> {
  late final DeviceClient _device = ref.read(deviceClientProvider);

  @override
  Widget build(BuildContext context) {
    final state = ref.watch(passphraseStateProvider).value;
    if (state == null) return const SizedBox.shrink();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const GroupTitle('Recovery key', subtitle: 'Needed to add a device or restore an encrypted backup.'),
        ...switch (state) {
          PassphraseState.none => [
            ListRow(
              title: 'Make a recovery key',
              subtitle: 'Made when you turn on backup or encrypt a backup file.',
              onTap: _make,
            ),
          ],
          PassphraseState.unknown => [
            ListRow(title: _makeNew, subtitle: 'This device can\'t show the current one.', onTap: _change),
          ],
          PassphraseState.known => [
            ListRow(title: 'Show recovery key', onTap: _show),
            ListRow(title: 'Change recovery key', onTap: _change),
          ],
        },
      ],
    );
  }

  /// The credential first; then the passphrase in a dialog, out of screenshots while it shows.
  Future<void> _show() async {
    if (!await unlocked(_device, 'Show your recovery key')) return;
    final read = await ref.read(backupClientProvider).passphrase();
    if (!mounted) return;
    switch (read) {
      case PassphraseShown(:final text):
        await showPassphrase(context, device: _device, passphrase: text);
      // The unlock expired before it was read (it lasts two minutes): ask again.
      case PassphraseLocked():
        showToast(context, 'Unlock again to show your recovery key');
      // Forgotten since the page loaded (the screen lock was removed): say so as on a fresh load.
      case PassphraseUnknown():
        ref.invalidate(passphraseStateProvider);
    }
  }

  /// Explains what changing does, then the credential and a new passphrase.
  Future<void> _change() async {
    if (!await confirm(
          context,
          title: 'Change your recovery key?',
          message: 'Your other devices will ask for the new key. Older backup files still need the old one.',
          action: 'Change',
        ) ||
        !mounted) {
      return;
    }
    if (!await unlocked(_device, 'Change your recovery key') || !mounted) return;
    await _make();
  }

  Future<void> _make() async {
    if (await makePassphrase(context, device: _device, backup: ref.read(backupClientProvider)) && mounted) {
      ref.invalidate(passphraseStateProvider);
    }
  }
}
