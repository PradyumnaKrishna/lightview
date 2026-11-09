// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../infrastructure/engine/clients.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import 'backup_strings.dart';

// The backup passphrase's dialogs, shared by Backup and Backup passphrase: making a new
// one (shown once, typed back) and asking for an existing one.

/// Whether [text], digits only, is a whole passphrase: the engine's are 30 digits, and
/// anything else would come back wrong.
bool isPassphrase(String text) => RegExp(r'^\d{30}$').hasMatch(text);

/// Makes a new backup passphrase: shown once in groups of five, out of screenshots, then
/// typed back before [BackupClient.setPassphrase] keeps it. True once kept; false when
/// the user stopped before, and then nothing changed.
Future<bool> makePassphrase(BuildContext context, {required DeviceClient device, required BackupClient backup}) async {
  final passphrase = await backup.newPassphrase();
  if (!context.mounted) return false;
  // Out of screenshots and the recent apps list while the passphrase shows or is typed.
  await device.setSecureScreen(on: true);
  try {
    if (!context.mounted || !await _noted(context, device, passphrase) || !context.mounted) return false;
    final typed = await askText(
      context,
      title: 'Type the passphrase',
      action: 'Done',
      label: BackupStrings.passphrase,
      keyboardType: TextInputType.number,
      inputFormatters: [FilteringTextInputFormatter.digitsOnly],
      valid: (text) => text == passphrase,
    );
    if (typed == null) return false;
    await backup.setPassphrase(passphrase);
    return true;
  } finally {
    await device.setSecureScreen(on: false);
  }
}

/// Shows [passphrase] once with Copy; true when the user says they wrote it down.
Future<bool> _noted(BuildContext context, DeviceClient device, String passphrase) async =>
    await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (context) => AlertDialog(
        title: const Text('Your backup passphrase'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.m,
          children: [
            const Text('Write it down and keep it safe. ${BackupStrings.passphraseUse}'),
            PassphraseText(passphrase),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await device.copySecret(passphrase);
              if (context.mounted) showToast(context, BackupStrings.copied);
            },
            child: const Text('Copy'),
          ),
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text(BackupStrings.notNow)),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('I wrote it down')),
        ],
      ),
    ) ??
    false;

/// Asks for an existing backup passphrase under [title], digits only, until it is whole;
/// null when cancelled.
Future<String?> askPassphrase(BuildContext context, {required String title, required String action}) => askText(
  context,
  title: title,
  action: action,
  label: BackupStrings.passphrase,
  keyboardType: TextInputType.number,
  inputFormatters: [FilteringTextInputFormatter.digitsOnly],
  valid: isPassphrase,
);

/// A passphrase as written down, in groups of five digits. Not selectable, so it reaches
/// the clipboard only through Copy, which clears it after a minute.
class PassphraseText extends StatelessWidget {
  const PassphraseText(this.passphrase, {super.key});

  final String passphrase;

  @override
  Widget build(BuildContext context) =>
      Text(BackupStrings.grouped(passphrase), style: Theme.of(context).textTheme.titleLarge);
}
