// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:clock/clock.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../infrastructure/engine/clients.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'backup_strings.dart';

/// Asks for the phone's credential with [reason]; true once given, or when the phone has no
/// screen lock (the user chose none, so nothing is guarded).
Future<bool> unlocked(DeviceClient device, String reason) async {
  final outcome = await device.authenticate(reason);
  if (outcome == AuthOutcome.passed) _unlockedAt[device] = clock.now();
  return outcome != AuthOutcome.failed;
}

final _unlockedAt = Expando<DateTime>();

/// The credential right before the engine keeps a recovery key (setting one, or joining
/// with one): the phone keeps its text, to show again, only within two minutes of an
/// unlock, and a flow's dialogs can outlast that. One given in the last minute counts, so
/// a flow that has just asked doesn't ask twice, and the minute left covers the engine's
/// work. True as [unlocked].
Future<bool> unlockedToKeep(DeviceClient device, String reason) async {
  if (_unlockedAt[device] case final at? when clock.now().difference(at) < const Duration(minutes: 1)) return true;
  return unlocked(device, reason);
}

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

/// True once kept; false when the user cancelled or the credential failed, and nothing changed.
Future<bool> makePassphrase(BuildContext context, {required DeviceClient device, required BackupClient backup}) async {
  final passphrase = await backup.newPassphrase();
  if (!context.mounted) return false;
  final keep = await _showSecret(
    context,
    device,
    passphrase,
    title: 'Your new recovery key',
    message: 'Save it somewhere safe, like a password manager.',
    cancellable: true,
  );
  if (!keep || !await unlockedToKeep(device, 'Keep your recovery key')) return false;
  if (!await backup.setPassphrase() && context.mounted) {
    await tell(
      context,
      title: 'Keep your copy',
      message: 'This device couldn\'t keep your new recovery key to show again.',
    );
  }
  return true;
}

/// Shows the kept [passphrase], out of screenshots, until the user taps Got it; [title]
/// and [message] for a key the engine has just changed.
Future<void> showPassphrase(
  BuildContext context, {
  required DeviceClient device,
  required String passphrase,
  String title = 'Your recovery key',
  String? message,
}) => _showSecret(context, device, passphrase, title: title, message: message, cancellable: false);

Future<bool> _showSecret(
  BuildContext context,
  DeviceClient device,
  String passphrase, {
  required String title,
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
            title: Text(title),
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
              FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Got it')),
            ],
          ),
        ) ??
        false;
  } finally {
    await device.setSecureScreen(on: false);
  }
}

/// Null when cancelled, or when [onForgot] closed the prompt.
Future<String?> askPassphrase(
  BuildContext context, {
  required DeviceClient device,
  required String message,
  required String action,
  String? error,
  VoidCallback? onForgot,
}) async {
  await device.setSecureScreen(on: true);
  try {
    if (!context.mounted) return null;
    return await askText(
      context,
      title: 'Enter your recovery key',
      message: message,
      error: error,
      action: action,
      label: 'Recovery key',
      // A text keyboard that keeps the passphrase out of its suggestions and learning.
      keyboardType: TextInputType.visiblePassword,
      private: true,
      textCapitalization: TextCapitalization.characters,
      inputFormatters: [FilteringTextInputFormatter.allow(RegExp('[0-9A-Za-z -]')), _UpperCase()],
      valid: isPassphrase,
      extra: onForgot == null ? null : ('Forgot recovery key?', onForgot),
    );
  } finally {
    await device.setSecureScreen(on: false);
  }
}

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
          if (context.mounted) showToast(context, 'Copied', kind: ToastKind.success);
        },
        child: Padding(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.m,
            children: [
              Text(BackupStrings.grouped(passphrase), style: context.textStyles.code),
              Row(
                spacing: Space.xs,
                children: [
                  Icon(Icons.copy, size: IconSizes.small, color: palette.muted),
                  Text('Tap to copy', style: text.labelMedium?.copyWith(color: palette.muted)),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
