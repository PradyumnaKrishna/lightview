// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'also_back_up_dialog.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';
import 'sync_join.dart';

// Each flow returns whether sync is now on here, or null when nothing changed, which
// Backup's switch shows until the pushed status agrees.

/// The credential, then what is kept in Drive and what isn't, then what this device also
/// backs up there, then joining or starting.
Future<bool?> turnSyncOn(BuildContext context, WidgetRef ref) async {
  if (!await unlocked(ref.read(deviceClientProvider), 'Back up to Drive') ||
      !context.mounted ||
      !await confirm(
        context,
        title: 'Back up to Drive?',
        message:
            'Favorites, albums, archive and hidden are kept encrypted in a private folder in your Drive, and your '
            'other devices get them. Photos aren\'t uploaded.',
        action: 'Turn on',
      ) ||
      !context.mounted ||
      await chooseAlsoBackUp(context, ref) == null ||
      !context.mounted) {
    return null;
  }
  return joinLibrary(context, ref, askFirst: false);
}

/// Asks first, then turns sync off here; albums and favorites stay.
Future<bool?> turnSyncOff(BuildContext context, WidgetRef ref) async {
  if (!await confirm(
        context,
        title: 'Turn off backup here?',
        message: 'Albums and favorites stay here and in Drive.',
        action: 'Turn off',
      ) ||
      !context.mounted) {
    return null;
  }
  await ref.read(syncClientProvider).turnOff();
  return false;
}

/// Joins the library's data in Drive, or starts it ([joinSync]); [askFirst] asks for the
/// library's passphrase first, as it was changed on another device. A forgotten recovery
/// key leads to [forgotRecoveryKey].
Future<bool?> joinLibrary(BuildContext context, WidgetRef ref, {required bool askFirst}) async {
  final joined = await joinSync(context, ref, askFirst: askFirst);
  if (!context.mounted) return null;
  switch (joined) {
    case Joined.on:
      showToast(context, askFirst ? 'Recovery key updated' : 'Backup is on');
      if (!askFirst) await _offerKnownPassphrase(context, ref);
      return true;
    case Joined.forgot:
      return forgotRecoveryKey(context, ref);
    case Joined.stopped:
      return null;
  }
}

Future<bool?> forgotRecoveryKey(BuildContext context, WidgetRef ref) async {
  if (!await confirm(
        context,
        title: 'Forgot your recovery key?',
        message: 'It can\'t be recovered. Delete Light View data in Drive to start again with a new key.',
        action: 'Continue',
      ) ||
      !context.mounted ||
      !await deleteDriveData(context, ref)) {
    return null;
  }
  if (!context.mounted ||
      !await confirm(
        context,
        title: 'Turn on backup again?',
        message: 'A new recovery key will be made. Backup starts again once the old data is deleted.',
        action: 'Turn on',
      ) ||
      !context.mounted ||
      !await makePassphrase(context, device: ref.read(deviceClientProvider), backup: ref.read(backupClientProvider)) ||
      !context.mounted) {
    return false;
  }
  // With no library in Drive, turning on starts it with the passphrase just made.
  return await joinLibrary(context, ref, askFirst: false) ?? false;
}

/// The credential, then what is deleted and what isn't, then the ask to delete, which
/// returns at once: Backup shows the deletion going on. True once asked, and sync is off
/// here. A device on an older version refuses it: the user is told which and the risk,
/// and may delete anyway.
Future<bool> deleteDriveData(BuildContext context, WidgetRef ref) async {
  if (!await unlocked(ref.read(deviceClientProvider), 'Delete Light View data in Drive') ||
      !context.mounted ||
      !await confirm(
        context,
        title: 'Delete Light View data in Drive?',
        message: 'Deletes every backup in Drive and turns off backup here. Albums and favorites on this device stay.',
        action: 'Delete',
        destructive: true,
      )) {
    return false;
  }
  if (!context.mounted) return false;
  var outcome = await ref.read(syncClientProvider).deleteDriveData();
  if (outcome case DeleteDriveDataRefused(:final device) when context.mounted) {
    if (!await confirm(
          context,
          title: '$device needs an update',
          message:
              '$device may put the old backup back until Light View is updated there. '
              'Update it first, or turn backup off there.',
          action: 'Delete anyway',
          destructive: true,
        ) ||
        !context.mounted) {
      return false;
    }
    outcome = await ref.read(syncClientProvider).deleteDriveData(force: true);
  }
  if (!context.mounted) return false;
  switch (outcome) {
    case DeleteDriveDataStarted():
      return true;
    case DeleteDriveDataCancelled() || DeleteDriveDataRefused():
      return false;
    case DeleteDriveDataFailed(:final problem):
      await tell(context, title: 'Couldn\'t delete', message: BackupStrings.syncProblem(problem));
      return false;
  }
}

Future<void> _offerKnownPassphrase(BuildContext context, WidgetRef ref) async {
  final backup = ref.read(backupClientProvider);
  if (await backup.passphraseKnown() || !context.mounted) return;
  if (await confirm(
        context,
        title: 'Make a new recovery key?',
        message: 'This device can\'t show the current one. Your other devices will ask for the new key.',
        action: BackupStrings.makeNewKey,
      ) &&
      context.mounted) {
    await makePassphrase(context, device: ref.read(deviceClientProvider), backup: backup);
  }
}
