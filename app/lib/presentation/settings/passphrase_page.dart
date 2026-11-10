// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/backup.dart';
import '../../infrastructure/engine/clients.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';

/// Settings › Library › Backup › Recovery key: whether one is
/// set, showing it in a dialog after the credential (out of screenshots while it shows),
/// and changing it, or making one when this phone doesn't know its own.
class PassphrasePage extends ConsumerStatefulWidget {
  const PassphrasePage({super.key});

  @override
  ConsumerState<PassphrasePage> createState() => _PassphrasePageState();
}

class _PassphrasePageState extends ConsumerState<PassphrasePage> {
  late final DeviceClient _device = ref.read(deviceClientProvider);

  @override
  Widget build(BuildContext context) {
    final state = ref.watch(passphraseStateProvider);
    return PageScaffold(
      title: BackupStrings.passphraseTitle,
      body: AsyncBody(
        values: [state],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(passphraseStateProvider),
        builder: (context) => ListView(
          children: [
            Padding(
              padding: const EdgeInsets.all(Space.l),
              child: Text(BackupStrings.passphraseUse, style: TextStyle(color: context.palette.muted)),
            ),
            if (state.requireValue == PassphraseState.none) ...[
              const ListRow(
                icon: Icons.key_off_outlined,
                title: BackupStrings.passphraseNotSet,
                subtitle: BackupStrings.passphraseNotSetDetail,
              ),
              ListRow(icon: Icons.add, title: BackupStrings.makeNew, onTap: _make),
            ] else if (state.requireValue == PassphraseState.unknown) ...[
              const ListRow(
                icon: Icons.help_outline,
                title: BackupStrings.passphraseUnknown,
                subtitle: BackupStrings.passphraseUnknownDetail,
              ),
              ListRow(icon: Icons.autorenew, title: BackupStrings.makeNew, onTap: _change),
            ] else ...[
              const ListRow(icon: Icons.key_outlined, title: BackupStrings.passphraseSet),
              ListRow(icon: Icons.visibility_outlined, title: BackupStrings.showPassphrase, onTap: _show),
              ListRow(icon: Icons.autorenew, title: BackupStrings.changePassphrase, onTap: _change),
            ],
          ],
        ),
      ),
    );
  }

  /// The credential first; then the passphrase in a dialog, out of screenshots while it shows.
  Future<void> _show() async {
    if (!await unlocked(_device, BackupStrings.showReason)) return;
    final read = await ref.read(backupClientProvider).passphrase();
    if (!mounted) return;
    switch (read) {
      case PassphraseShown(:final text):
        await showPassphrase(context, device: _device, passphrase: text);
      // The unlock expired before it was read (it lasts two minutes): ask again.
      case PassphraseLocked():
        showToast(context, BackupStrings.unlockAgain);
      // Forgotten since the page loaded (the screen lock was removed): say so as on a fresh load.
      case PassphraseUnknown():
        ref.invalidate(passphraseStateProvider);
    }
  }

  /// Explains what changing does, then the credential and a new passphrase.
  Future<void> _change() async {
    if (!await confirm(
          context,
          title: BackupStrings.changeTitle,
          message: BackupStrings.changeMessage,
          action: BackupStrings.change,
        ) ||
        !mounted) {
      return;
    }
    if (!await unlocked(_device, BackupStrings.changeReason) || !mounted) return;
    await _make();
  }

  Future<void> _make() async {
    if (await makePassphrase(context, device: _device, backup: ref.read(backupClientProvider)) && mounted) {
      ref.invalidate(passphraseStateProvider);
    }
  }
}
