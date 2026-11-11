// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'backup_strings.dart';
import 'file_backup.dart';
import 'passphrase_flow.dart';

/// Settings › Library › Backup: the same choices on all the user's
/// devices through Google Drive, with its pushed status; backup files; and a link to the
/// backup passphrase. Turning sync on, backing up and restoring ask for the credential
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

  @override
  Widget build(BuildContext context) {
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the sheet has them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final status = ref.watch(syncStatusProvider).value;
    // Once the pushed status agrees, it alone decides again.
    if (status?.on == _switched) _switched = null;
    final on = _switched ?? status?.on ?? false;
    final progress = status?.progress;
    return PageScaffold(
      title: 'Backup',
      body: ListView(
        children: [
          const GroupTitle('Google Drive', divider: false),
          SwitchListTile(
            value: on,
            onChanged: status == null ? null : (turnOn) => turnOn ? _turnOn() : _turnOff(),
            title: const Text('Sync this device'),
            subtitle: const Text('Favorites, albums, archive and hidden items. Photos aren\'t uploaded.'),
          ),
          if (on && status != null) ...[
            // One row: tapping syncs, and its subtitle says when it last did, or how a run goes.
            ListRow(
              icon: status.problem == null || progress != null ? Icons.sync : Icons.error_outline,
              title: 'Sync now',
              subtitle: BackupStrings.syncState(status),
              onTap: progress == null ? () => ref.read(syncClientProvider).syncNow() : null,
              // While it runs, Cancel stops it; there is no pause, the next sync goes on from there.
              trailing: progress != null
                  ? TextButton(onPressed: ref.read(syncClientProvider).cancelSync, child: const Text('Cancel'))
                  : status.problem == SyncProblem.passphraseChanged
                  ? TextButton(onPressed: () => _join(askFirst: true), child: const Text('Enter new key'))
                  : null,
            ),
            if (progress != null)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(value: progress.total > 0 ? progress.done / progress.total : null),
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
          // Only when there is something in Drive to delete.
          if (ref.watch(syncDriveDataProvider).value ?? false)
            ListRow(
              icon: Icons.delete_outline,
              title: BackupStrings.deleteDriveData,
              destructive: true,
              onTap: _deleteDriveData,
            ),
          const GroupTitle('To a file'),
          ListRow(icon: Icons.folder_outlined, title: 'Saved to', subtitle: folder),
          ListRow(
            icon: Icons.backup_outlined,
            title: 'Back up now',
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

  /// The credential, then what is kept in Drive and what isn't, then joining or starting.
  Future<void> _turnOn() async {
    if (!await unlocked(ref.read(deviceClientProvider), 'Sync this device') ||
        !mounted ||
        !await confirm(
          context,
          title: 'Sync this device?',
          message:
              'Favorites, albums, archive and hidden items are kept encrypted in a private folder in your Google '
              'Drive. Photos aren\'t uploaded.',
          action: BackupStrings.turnOn,
        )) {
      return;
    }
    await _join(askFirst: false);
  }

  /// Joins the library's data in Drive, or starts it: with this phone's passphrase, a new
  /// one shown once when there is none, or the library's, asked until right or cancelled.
  /// [askFirst] asks for the library's passphrase before trying: it was changed on
  /// another device while sync is on, and joining with it makes it this phone's.
  Future<void> _join({required bool askFirst}) async {
    final sync = ref.read(syncClientProvider);
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    var outcome = askFirst ? const TurnOnNeedsPassphrase(libraryExists: true) : await sync.turnOn();
    var made = false;
    while (true) {
      if (!mounted) return;
      String? passphrase;
      switch (outcome) {
        case TurnedOn(:final created):
          setState(() => _switched = true);
          showToast(context, askFirst ? 'Recovery key updated' : BackupStrings.turnedOn(created: created));
          if (!askFirst) await _offerKnownPassphrase();
          return;
        case TurnOnCancelled():
          return;
        case TurnOnFailed(:final reason, :final problem):
          await tell(context, title: 'Couldn\'t turn on sync', message: reason ?? BackupStrings.syncProblem(problem));
          return;
        // Asked again after a passphrase was made would loop; the engine is not expected to.
        case TurnOnNeedsPassphrase(libraryExists: false) when made:
          await tell(context, title: 'Couldn\'t turn on sync', message: BackupStrings.syncProblem(SyncProblem.unknown));
          return;
        case TurnOnNeedsPassphrase(libraryExists: false):
          if (!await makePassphrase(context, device: device, backup: backup)) return;
          made = true;
        case TurnOnNeedsPassphrase() || TurnOnWrongPassphrase():
          var forgot = false;
          passphrase = await askPassphrase(
            context,
            device: device,
            message: askFirst
                ? 'It was changed on another device.'
                : 'Find it on your other device, under Recovery key.',
            error: outcome is TurnOnWrongPassphrase ? BackupStrings.wrongPassphrase : null,
            action: 'Continue',
            onForgot: () => forgot = true,
          );
          if (forgot) return _forgot();
          if (passphrase == null) return;
      }
      outcome = await sync.turnOn(passphrase: passphrase);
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
          action: BackupStrings.turnOn,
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
    if (!await unlocked(ref.read(deviceClientProvider), BackupStrings.deleteDriveData) ||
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
          setState(() => _switched = false);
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
    if (mounted) setState(() => _switched = false);
  }
}
