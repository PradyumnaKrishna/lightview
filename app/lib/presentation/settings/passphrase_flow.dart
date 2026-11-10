// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../infrastructure/engine/clients.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'backup_strings.dart';

// The recovery key's dialogs (the backup passphrase), shared by Backup and Recovery key: making a new
// one, showing the one kept, and asking for an existing one.

final _legacy = RegExp(r'^\d{30}$');
final _crockford = RegExp(r'^[0-9A-HJKMNP-TV-Z]{24}$');

/// Whether [text] is a whole passphrase, read as the engine's `Passphrase.parse` reads it:
/// 24 characters of Crockford's base32 (case, spaces and dashes don't matter, and O, I and
/// L read as 0, 1 and 1), or the 30 digits of a passphrase made before letters were used.
/// Anything else would come back wrong.
bool isPassphrase(String text) {
  final bare = text.replaceAll(RegExp('[ -]'), '');
  if (_legacy.hasMatch(bare)) return true;
  final normal = bare.toUpperCase().replaceAll('O', '0').replaceAll(RegExp('[IL]'), '1');
  return _crockford.hasMatch(normal);
}

/// Makes a new backup passphrase and shows it, out of screenshots, with Cancel and Got it;
/// only Got it keeps it ([BackupClient.setPassphrase]). True once kept; false when the
/// user cancelled, and then nothing changed. It can be seen again under Recovery key,
/// so it isn't typed back.
Future<bool> makePassphrase(BuildContext context, {required DeviceClient device, required BackupClient backup}) async {
  final passphrase = await backup.newPassphrase();
  if (!context.mounted) return false;
  final keep = await _showSecret(
    context,
    device,
    passphrase,
    message: BackupStrings.newPassphraseMessage,
    cancellable: true,
  );
  if (!keep) return false;
  await backup.setPassphrase(passphrase);
  return true;
}

/// Shows the kept [passphrase], out of screenshots, until the user taps Got it.
Future<void> showPassphrase(BuildContext context, {required DeviceClient device, required String passphrase}) =>
    _showSecret(context, device, passphrase, cancellable: false);

/// The passphrase dialog: [passphrase] in a [PassphraseBlock] under an optional [message],
/// with Got it (true) and, when [cancellable], Cancel on the left (false). The screen is
/// secure while it shows.
Future<bool> _showSecret(
  BuildContext context,
  DeviceClient device,
  String passphrase, {
  String? message,
  required bool cancellable,
}) async {
  // Out of screenshots and the recent apps list while the passphrase shows.
  await device.setSecureScreen(on: true);
  try {
    if (!context.mounted) return false;
    return await showDialog<bool>(
          context: context,
          barrierDismissible: false,
          builder: (context) => AlertDialog(
            title: const Text(BackupStrings.newPassphraseTitle),
            content: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              spacing: Space.l,
              children: [
                if (message != null) Text(message),
                PassphraseBlock(passphrase, device: device),
              ],
            ),
            actionsAlignment: cancellable ? MainAxisAlignment.spaceBetween : null,
            actions: [
              if (cancellable)
                TextButton(
                  onPressed: () => Navigator.pop(context, false),
                  child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
                ),
              FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text(BackupStrings.gotIt)),
            ],
          ),
        ) ??
        false;
  } finally {
    await device.setSecureScreen(on: false);
  }
}

/// Asks for an existing backup passphrase under [title] until it is whole; null when
/// cancelled. Letters show in upper case as typed. [onForgot], when given, adds "Forgot it?"
/// beside Cancel: it closes the prompt (null) and runs.
Future<String?> askPassphrase(
  BuildContext context, {
  required String title,
  required String action,
  VoidCallback? onForgot,
}) => askText(
  context,
  title: title,
  action: action,
  label: BackupStrings.passphrase,
  // A text keyboard that keeps the passphrase out of its suggestions.
  keyboardType: TextInputType.visiblePassword,
  textCapitalization: TextCapitalization.characters,
  inputFormatters: [FilteringTextInputFormatter.allow(RegExp('[0-9A-Za-z -]')), _UpperCase()],
  valid: isPassphrase,
  extra: onForgot == null ? null : (BackupStrings.forgot, onForgot),
);

class _UpperCase extends TextInputFormatter {
  @override
  TextEditingValue formatEditUpdate(TextEditingValue oldValue, TextEditingValue newValue) =>
      newValue.copyWith(text: newValue.text.toUpperCase());
}

/// A passphrase as written down, in groups ([BackupStrings.grouped]), in a code block that
/// copies it when tapped. Not selectable, so it reaches the clipboard only through
/// [DeviceClient.copySecret], which clears it after a minute.
class PassphraseBlock extends StatelessWidget {
  const PassphraseBlock(this.passphrase, {super.key, required this.device});

  final String passphrase;
  final DeviceClient device;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final shape = BorderRadius.circular(Radii.m);
    return Material(
      color: palette.background,
      borderRadius: shape,
      child: InkWell(
        borderRadius: shape,
        onTap: () async {
          await device.copySecret(passphrase);
          if (context.mounted) showToast(context, BackupStrings.copied, kind: ToastKind.success);
        },
        child: Padding(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.m,
            children: [
              Text(
                BackupStrings.grouped(passphrase),
                style: text.titleLarge?.copyWith(fontFamily: 'monospace', letterSpacing: 1.5, height: 1.5),
              ),
              Row(
                spacing: Space.xs,
                children: [
                  Icon(Icons.copy, size: IconSizes.small, color: palette.muted),
                  Text(BackupStrings.tapToCopy, style: text.labelMedium?.copyWith(color: palette.muted)),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
