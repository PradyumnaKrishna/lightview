// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/toast.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';

/// Backup's recovery key group: showing it in a dialog after the credential (out of
/// screenshots while it shows) and changing it, or making one when there is none or this
/// phone doesn't know its own. Nothing shows until its state is known. A key that replaced
/// the user's from another device is pointed out until they are shown it.
class RecoveryKeyGroup extends ConsumerStatefulWidget {
  const RecoveryKeyGroup({super.key});

  @override
  ConsumerState<RecoveryKeyGroup> createState() => _RecoveryKeyGroupState();
}

class _RecoveryKeyGroupState extends ConsumerState<RecoveryKeyGroup> {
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
            ListRow(
              title: BackupStrings.makeNewKey,
              subtitle: 'This device can\'t show the current one.',
              onTap: _change,
            ),
          ],
          PassphraseState.known => [
            ListRow(
              title: 'Show recovery key',
              subtitle: ref.watch(syncStatusProvider).value?.keyReplaced == true ? 'Changed on another device' : null,
              onTap: _show,
            ),
            ListRow(title: 'Change recovery key', onTap: _change),
          ],
        },
      ],
    );
  }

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
    await _make();
  }

  Future<void> _make() async {
    if (await makePassphrase(context, device: _device, backup: ref.read(backupClientProvider)) && mounted) {
      ref.invalidate(passphraseStateProvider);
    }
  }
}
