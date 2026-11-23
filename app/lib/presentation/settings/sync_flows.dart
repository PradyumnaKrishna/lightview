// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'backup_level_dialog.dart';
import 'backup_text.dart';
import 'passphrase_flow.dart';
import 'sync_join.dart';

// Each flow returns whether sync is now on here, or null when nothing changed, which
// Backup's switch shows until the pushed status agrees.

/// The Backup level picked is kept only once sync is on.
Future<bool?> turnSyncOn(BuildContext context, WidgetRef ref) async {
  if (!await unlocked(ref.read(deviceClientProvider), 'Sync your collections') ||
      !context.mounted ||
      !await confirm(
        context,
        title: 'Sync your collections?',
        message:
            'Albums, favorites, archive and hidden are kept encrypted in your Drive and stay the same on all your '
            'devices. Photos aren\'t uploaded.',
        action: 'Turn on',
      ) ||
      !context.mounted) {
    return null;
  }
  final level = await askBackupLevel(context, ref, firstTime: true);
  if (level == null || !context.mounted) return null;
  // Read now: the page that asked may be gone once joined.
  final settings = ref.read(settingsClientProvider);
  final on = await joinLibrary(context, ref, askFirst: false);
  if (on == true) await settings.updateSettings(SetSyncBackup(level));
  return on;
}

Future<bool?> turnSyncOff(BuildContext context, WidgetRef ref) async {
  if (!await confirm(
        context,
        title: 'Turn off sync here?',
        message: 'Collections stay here and in Drive.',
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
/// key leads to [forgotRecoveryKey]. True once joined, even when the page that asked
/// closed meanwhile, so the caller still applies what the user chose with it.
Future<bool?> joinLibrary(BuildContext context, WidgetRef ref, {required bool askFirst}) async {
  final joined = await joinSync(context, ref, askFirst: askFirst);
  if (!context.mounted) return joined == Joined.on ? true : null;
  switch (joined) {
    case Joined.on:
      showToast(context, askFirst ? 'Recovery key updated' : 'Sync is on');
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
        title: 'Turn on sync again?',
        message: 'A new recovery key will be made. Sync starts again once the old data is deleted.',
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

Future<bool> deleteDriveData(BuildContext context, WidgetRef ref) async {
  if (!await unlocked(ref.read(deviceClientProvider), 'Delete Light View data in Drive') ||
      !context.mounted ||
      !await confirm(
        context,
        title: 'Delete Light View data in Drive?',
        message:
            'Deletes synced collections and backups in Drive and turns off sync here. Collections on this device '
            'stay.',
        action: 'Delete',
        destructive: true,
      )) {
    return false;
  }
  if (!context.mounted) return false;
  final outcome = await ref.read(syncClientProvider).deleteDriveData();
  if (!context.mounted) return false;
  switch (outcome) {
    case DeleteDriveDataStarted():
      return true;
    case DeleteDriveDataCancelled():
      return false;
    case DeleteDriveDataFailed(:final problem):
      await tell(context, title: 'Couldn\'t delete', message: syncProblemText(problem));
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
        action: 'Make a new recovery key',
      ) &&
      context.mounted) {
    await makePassphrase(context, device: ref.read(deviceClientProvider), backup: backup);
  }
}
