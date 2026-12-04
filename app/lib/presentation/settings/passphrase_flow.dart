// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/device_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

final _crockford = RegExp(r'^[0-9A-HJKMNP-TV-Z]{24}$');

/// Read as the engine's `Passphrase.parse` reads it; anything else would come back wrong.
bool isPassphrase(String text) {
  final bare = text.replaceAll(RegExp('[ -]'), '');
  final normal = bare.toUpperCase().replaceAll('O', '0').replaceAll(RegExp('[IL]'), '1');
  return _crockford.hasMatch(normal);
}

/// Only Got it, then the credential, keeps it. It can be seen again on Backup, so it isn't typed
/// back; should this phone fail to keep its text, the user is told to keep their copy.
Future<bool> makePassphrase(BuildContext context, {required Device device, required Passphrase backup}) async {
  final passphrase = await backup.make();
  if (!context.mounted) return false;
  final l10n = context.l10n;
  final keep = await _showSecret(
    context,
    device,
    passphrase,
    title: l10n.backupKeyNewTitle,
    message: l10n.backupKeySaveSafe,
    cancellable: true,
  );
  if (!keep || !await device.unlockToKeep(l10n.backupKeyKeepReason)) return false;
  if (!await backup.keep() && context.mounted) {
    await tell(context, title: l10n.backupKeyKeepCopyTitle, message: l10n.backupKeyKeepCopyMessage);
  }
  return true;
}

Future<void> showPassphrase(
  BuildContext context, {
  required Device device,
  required String passphrase,
  String? title,
  String? message,
}) => _showSecret(
  context,
  device,
  passphrase,
  title: title ?? context.l10n.backupKeyTitle,
  message: message,
  cancellable: false,
);

Future<bool> _showSecret(
  BuildContext context,
  Device device,
  String passphrase, {
  required String title,
  String? message,
  required bool cancellable,
}) async {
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
              FilledButton(onPressed: () => Navigator.pop(context, true), child: Text(context.l10n.backupKeyGotIt)),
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
  required Device device,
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
      title: context.l10n.backupKeyEnterTitle,
      message: message,
      error: error,
      action: action,
      label: context.l10n.backupKeyLabel,
      // A text keyboard that keeps the passphrase out of its suggestions and learning.
      keyboardType: TextInputType.visiblePassword,
      private: true,
      textCapitalization: TextCapitalization.characters,
      inputFormatters: [FilteringTextInputFormatter.allow(RegExp('[0-9A-Za-z -]')), _UpperCase()],
      valid: isPassphrase,
      extra: onForgot == null ? null : (context.l10n.backupKeyForgot, onForgot),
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

/// Not selectable, so it reaches the clipboard only through [Device.copySecret], which clears
/// it after a minute.
class PassphraseBlock extends StatelessWidget {
  const PassphraseBlock(this.passphrase, {super.key, required this.device});

  final String passphrase;
  final Device device;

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
          if (context.mounted) showToast(context, context.l10n.backupKeyCopied, kind: ToastKind.success);
        },
        child: Padding(
          padding: const EdgeInsets.all(Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.m,
            children: [
              Text(_grouped(passphrase), style: context.textStyles.code),
              Row(
                spacing: Space.xs,
                children: [
                  Icon(Icons.copy, size: IconSizes.small, color: palette.muted),
                  Text(context.l10n.backupKeyTapToCopy, style: text.labelMedium?.copyWith(color: palette.muted)),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

String _grouped(String passphrase) =>
    [for (var i = 0; i < passphrase.length; i += 4) passphrase.substring(i, min(i + 4, passphrase.length))].join(' ');
