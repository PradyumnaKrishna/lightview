// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../infrastructure/engine/clients.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'passphrase_flow.dart';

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
    final l10n = context.l10n;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Divider(height: Space.xxl),
        ...switch (state) {
          PassphraseState.none => [ListRow(title: l10n.backupKeyMake, subtitle: l10n.backupKeyNeeded, onTap: _make)],
          PassphraseState.unknown => [
            ListRow(title: l10n.backupKeyMakeNew, subtitle: l10n.backupKeyCantShow, onTap: _change),
          ],
          PassphraseState.known => [
            ListRow(
              title: l10n.backupKeyShow,
              subtitle: ref.watch(syncStatusProvider).value?.keyReplaced == true
                  ? l10n.backupKeyChangedElsewhere
                  : l10n.backupKeyNeeded,
              onTap: _show,
            ),
            ListRow(title: l10n.backupKeyChange, onTap: _change),
          ],
        },
      ],
    );
  }

  Future<void> _show() async {
    if (!await unlocked(_device, context.l10n.backupKeyShowReason)) return;
    final read = await ref.read(backupClientProvider).passphrase();
    if (!mounted) return;
    switch (read) {
      case PassphraseShown(:final text):
        await showPassphrase(context, device: _device, passphrase: text);
      // The unlock expired before it was read (it lasts two minutes): ask again.
      case PassphraseLocked():
        showToast(context, context.l10n.backupKeyUnlockAgain);
      // Forgotten since the page loaded (the screen lock was removed): say so as on a fresh load.
      case PassphraseUnknown():
        ref.invalidate(passphraseStateProvider);
    }
  }

  Future<void> _change() async {
    if (!await confirm(
          context,
          title: context.l10n.backupKeyChangeTitle,
          message: context.l10n.backupKeyChangeMessage,
          action: context.l10n.backupKeyChangeAction,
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
