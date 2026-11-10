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
              child: Text(
                'Needed to add a device or restore an encrypted backup. It can\'t be recovered.',
                style: TextStyle(color: context.palette.muted),
              ),
            ),
            if (state.requireValue == PassphraseState.none) ...[
              const ListRow(
                icon: Icons.key_off_outlined,
                title: 'No recovery key yet',
                subtitle: 'Made when you turn on sync or encrypt a backup.',
              ),
              ListRow(icon: Icons.add, title: BackupStrings.makeNew, onTap: _make),
            ] else if (state.requireValue == PassphraseState.unknown) ...[
              const ListRow(
                icon: Icons.help_outline,
                title: 'This device can\'t show your recovery key',
                subtitle: 'Made before keys were kept. Make a new one to see it here.',
              ),
              ListRow(icon: Icons.autorenew, title: BackupStrings.makeNew, onTap: _change),
            ] else ...[
              const ListRow(icon: Icons.key_outlined, title: 'Your recovery key is set'),
              ListRow(icon: Icons.visibility_outlined, title: 'Show recovery key', onTap: _show),
              ListRow(icon: Icons.autorenew, title: 'Change recovery key', onTap: _change),
            ],
          ],
        ),
      ),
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
          message: 'Other devices keep syncing. Older backup files still need the old key.',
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
