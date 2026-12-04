// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/device_providers.dart';
import '../../providers/settings_providers.dart';
import '../../providers/sync_providers.dart';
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
  final l10n = context.l10n;
  if (!await ref.read(deviceProvider.notifier).unlock(l10n.syncUnlockReason) ||
      !context.mounted ||
      !await confirm(
        context,
        title: l10n.syncTurnOnTitle,
        message: l10n.syncTurnOnMessage,
        action: l10n.commonTurnOn,
      ) ||
      !context.mounted) {
    return null;
  }
  final level = await askBackupLevel(context, ref, firstTime: true);
  if (level == null || !context.mounted) return null;
  final settings = ref.read(settingsProvider.notifier);
  final on = await joinLibrary(context, ref);
  if (on == true) await settings.change(SetSyncBackup(level));
  return on;
}

Future<bool?> turnSyncOff(BuildContext context, WidgetRef ref) async {
  if (!await confirm(
        context,
        title: context.l10n.syncTurnOffTitle,
        message: context.l10n.syncTurnOffMessage,
        action: context.l10n.syncTurnOffAction,
      ) ||
      !context.mounted) {
    return null;
  }
  await ref.read(syncStatusProvider.notifier).turnOff();
  return false;
}

/// True once joined, even when the page that asked closed meanwhile, so the caller still
/// applies what the user chose with it.
Future<bool?> joinLibrary(BuildContext context, WidgetRef ref) async {
  final joined = await joinSync(context, ref);
  if (!context.mounted) return joined == Joined.on ? true : null;
  switch (joined) {
    case Joined.on:
      showToast(context, context.l10n.syncIsOn);
      await _offerKnownPassphrase(context, ref);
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
        title: context.l10n.syncForgotTitle,
        message: context.l10n.syncForgotMessage,
        action: context.l10n.commonContinue,
      ) ||
      !context.mounted ||
      !await deleteDriveData(context, ref)) {
    return null;
  }
  if (!context.mounted ||
      !await confirm(
        context,
        title: context.l10n.syncTurnOnAgainTitle,
        message: context.l10n.syncTurnOnAgainMessage,
        action: context.l10n.commonTurnOn,
      ) ||
      !context.mounted ||
      !await makePassphrase(
        context,
        device: ref.read(deviceProvider.notifier),
        backup: ref.read(passphraseStateProvider.notifier),
      ) ||
      !context.mounted) {
    return false;
  }
  return await joinLibrary(context, ref) ?? false;
}

Future<bool> deleteDriveData(BuildContext context, WidgetRef ref) async {
  final l10n = context.l10n;
  final sync = ref.read(syncStatusProvider.notifier);
  if (!await ref.read(deviceProvider.notifier).unlock(l10n.syncDeleteReason) ||
      !context.mounted ||
      !await confirm(
        context,
        title: l10n.syncDeleteTitle,
        message: l10n.syncDeleteMessage,
        action: l10n.commonDelete,
        destructive: true,
      )) {
    return false;
  }
  if (!context.mounted) return false;
  final outcome = await sync.deleteDriveData();
  if (!context.mounted) return false;
  switch (outcome) {
    case DeleteDriveDataStarted():
      return true;
    case DeleteDriveDataCancelled():
      return false;
    case DeleteDriveDataFailed(:final problem):
      await tell(context, title: l10n.syncCouldntDelete, message: syncProblemText(l10n, problem));
      return false;
  }
}

Future<void> _offerKnownPassphrase(BuildContext context, WidgetRef ref) async {
  final backup = ref.read(passphraseStateProvider.notifier);
  final device = ref.read(deviceProvider.notifier);
  if (await backup.known() || !context.mounted) return;
  if (await confirm(
        context,
        title: context.l10n.syncMakeNewKeyTitle,
        message: context.l10n.syncMakeNewKeyMessage,
        action: context.l10n.backupKeyMakeNew,
      ) &&
      context.mounted) {
    await makePassphrase(context, device: device, backup: backup);
  }
}
