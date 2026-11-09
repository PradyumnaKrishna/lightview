// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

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
import 'file_backup.dart';
import 'passphrase_flow.dart';

/// Settings › Library › Backup › Backup passphrase: whether one is
/// set, showing it after the credential (out of screenshots, hidden again on leaving),
/// and changing it, or making one when this phone doesn't know its own.
class PassphrasePage extends ConsumerStatefulWidget {
  const PassphrasePage({super.key});

  @override
  ConsumerState<PassphrasePage> createState() => _PassphrasePageState();
}

class _PassphrasePageState extends ConsumerState<PassphrasePage> {
  /// The passphrase while it shows; null while hidden.
  String? _shown;

  late final DeviceClient _device = ref.read(deviceClientProvider);

  @override
  void dispose() {
    if (_shown != null) unawaited(_device.setSecureScreen(on: false));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final state = ref.watch(passphraseStateProvider);
    final shown = _shown;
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
              if (shown == null)
                ListRow(icon: Icons.visibility_outlined, title: BackupStrings.showPassphrase, onTap: _show)
              else ...[
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                  child: PassphraseText(shown),
                ),
                ListRow(
                  icon: Icons.copy,
                  title: 'Copy',
                  onTap: () async {
                    await _device.copySecret(shown);
                    if (context.mounted) showToast(context, BackupStrings.copied);
                  },
                ),
                ListRow(icon: Icons.visibility_off_outlined, title: BackupStrings.hidePassphrase, onTap: _hide),
              ],
              ListRow(icon: Icons.autorenew, title: BackupStrings.changePassphrase, onTap: _change),
            ],
          ],
        ),
      ),
    );
  }

  /// The credential first; then the passphrase, out of screenshots while it shows.
  Future<void> _show() async {
    if (!await unlocked(_device, 'Show your backup passphrase')) return;
    final passphrase = await ref.read(backupClientProvider).passphrase();
    if (!mounted) return;
    // Forgotten since the page loaded: unexpected, so it says so as on a fresh load.
    if (passphrase == null) {
      ref.invalidate(passphraseStateProvider);
      return;
    }
    await _device.setSecureScreen(on: true);
    if (mounted) setState(() => _shown = passphrase);
  }

  Future<void> _hide() async {
    setState(() => _shown = null);
    await _device.setSecureScreen(on: false);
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
    if (!await unlocked(_device, 'Change your backup passphrase') || !mounted) return;
    await _make();
  }

  Future<void> _make() async {
    if (_shown != null) await _hide();
    if (!mounted) return;
    if (await makePassphrase(context, device: _device, backup: ref.read(backupClientProvider)) && mounted) {
      ref.invalidate(passphraseStateProvider);
    }
  }
}
