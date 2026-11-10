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
          const GroupTitle(BackupStrings.drive, divider: false),
          SwitchListTile(
            value: on,
            onChanged: status == null ? null : (turnOn) => turnOn ? _turnOn() : _turnOff(),
            title: const Text(BackupStrings.sameChoices),
            subtitle: const Text(BackupStrings.sameChoicesDetail),
          ),
          if (on && status != null) ...[
            ListRow(
              icon: switch (status) {
                SyncStatus(progress: _?) => Icons.sync,
                SyncStatus(problem: _?) => Icons.error_outline,
                _ => Icons.cloud_done_outlined,
              },
              title: BackupStrings.syncState(status),
              trailing: status.problem == SyncProblem.passphraseChanged && progress == null
                  ? TextButton(onPressed: () => _join(askFirst: true), child: const Text(BackupStrings.enterPassphrase))
                  : null,
            ),
            if (progress != null)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(value: progress.total > 0 ? progress.done / progress.total : null),
              ),
            ListRow(
              icon: Icons.sync,
              title: BackupStrings.updateNow,
              onTap: progress == null ? () => ref.read(syncClientProvider).syncNow() : null,
            ),
          ],
          ListRow(
            icon: Icons.devices_outlined,
            title: BackupStrings.devicesTitle,
            trailing: const Icon(Icons.chevron_right),
            onTap: () => context.push(Routes.settingsDevices),
          ),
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
            subtitle: 'Merges a Light View backup file into this device',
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
              'Photos are never copied, and backup files stay on this device until you move them. '
              'The files list hidden items. Sign-in and the crypt config aren\'t included.',
              style: TextStyle(color: context.palette.muted),
            ),
          ),
        ],
      ),
    );
  }

  /// The credential, then what is kept in Drive and what isn't, then joining or starting.
  Future<void> _turnOn() async {
    if (!await unlocked(ref.read(deviceClientProvider), BackupStrings.turnOnReason) ||
        !mounted ||
        !await confirm(
          context,
          title: BackupStrings.turnOnTitle,
          message: '${BackupStrings.turnOnKept} ${BackupStrings.turnOnNotKept}',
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
          showToast(context, askFirst ? BackupStrings.passphraseTakenUp : BackupStrings.turnedOn(created: created));
          if (!askFirst) await _offerKnownPassphrase();
          return;
        case TurnOnCancelled():
          return;
        case TurnOnFailed(:final reason, :final problem):
          await tell(context, title: BackupStrings.sameChoices, message: reason ?? BackupStrings.syncProblem(problem));
          return;
        // Asked again after a passphrase was made would loop; the engine is not expected to.
        case TurnOnNeedsPassphrase(libraryExists: false) when made:
          await tell(
            context,
            title: BackupStrings.sameChoices,
            message: BackupStrings.syncProblem(SyncProblem.unknown),
          );
          return;
        case TurnOnNeedsPassphrase(libraryExists: false):
          if (!await makePassphrase(context, device: device, backup: backup)) return;
          made = true;
        case TurnOnNeedsPassphrase() || TurnOnWrongPassphrase():
          var forgot = false;
          passphrase = await askPassphrase(
            context,
            device: device,
            title: switch (outcome) {
              TurnOnWrongPassphrase() => BackupStrings.wrongPassphrase,
              _ when askFirst => BackupStrings.changedPassphrase,
              _ => BackupStrings.otherPassphrase,
            },
            action: BackupStrings.join,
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
          title: BackupStrings.forgotTitle,
          message: BackupStrings.forgotMessage,
          action: BackupStrings.forgotAction,
        ) ||
        !await _deleteDriveData() ||
        !mounted ||
        !await confirm(
          context,
          title: BackupStrings.turnOnAgainTitle,
          message: BackupStrings.turnOnAgain,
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
          title: BackupStrings.deleteDriveDataTitle,
          message: BackupStrings.deleteDriveDataMessage,
          action: BackupStrings.delete,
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
          showToast(context, BackupStrings.driveDataDeleted, kind: ToastKind.success);
          return true;
        case DeleteDriveDataCancelled():
          return false;
        case DeleteDriveDataFailed(:final problem):
          if (!await confirm(
                context,
                title: BackupStrings.deleteFailedTitle,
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
          title: BackupStrings.unknownAfterJoinTitle,
          message: BackupStrings.unknownAfterJoin,
          action: BackupStrings.makeNew,
        ) &&
        mounted) {
      await makePassphrase(context, device: ref.read(deviceClientProvider), backup: backup);
    }
  }

  Future<void> _turnOff() async {
    if (!await confirm(
          context,
          title: BackupStrings.turnOffTitle,
          message: BackupStrings.turnOffMessage,
          action: BackupStrings.turnOff,
        ) ||
        !mounted) {
      return;
    }
    await ref.read(syncClientProvider).turnOff();
    if (mounted) setState(() => _switched = false);
  }
}
