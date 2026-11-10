// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../palette.dart';

Future<bool> confirm(
  BuildContext context, {
  required String title,
  String? message,
  required String action,
  bool destructive = false,
}) async =>
    await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(title),
        content: message == null ? null : Text(message),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
          ),
          FilledButton(
            style: destructive
                ? FilledButton.styleFrom(
                    backgroundColor: context.palette.danger,
                    foregroundColor: Theme.of(context).colorScheme.onError,
                  )
                : null,
            onPressed: () => Navigator.pop(context, true),
            child: Text(action),
          ),
        ],
      ),
    ) ??
    false;

Future<void> tell(BuildContext context, {required String title, required String message}) => showDialog<void>(
  context: context,
  builder: (context) => AlertDialog(
    title: Text(title),
    content: Text(message),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context), child: Text(MaterialLocalizations.of(context).okButtonLabel)),
    ],
  ),
);

/// Asks for one line of text; null when cancelled. [action] stays off until [valid]
/// accepts the trimmed text (by default, until it is not empty). [extra], when given, is a
/// text action on the left, beside Cancel (such as "Forgot recovery key?"): it closes the dialog, which
/// then gives null, and runs its callback. [private] keeps the text out of the keyboard's
/// suggestions, autocorrection and learning, for a secret.
Future<String?> askText(
  BuildContext context, {
  required String title,
  required String action,
  String? label,
  String initial = '',
  int? maxLength,
  TextInputType? keyboardType,
  bool private = false,
  TextCapitalization textCapitalization = TextCapitalization.none,
  List<TextInputFormatter>? inputFormatters,
  bool Function(String text)? valid,
  (String label, VoidCallback onPressed)? extra,
}) => showDialog<String>(
  context: context,
  builder: (_) => _TextDialog(
    title: title,
    action: action,
    label: label,
    initial: initial,
    maxLength: maxLength,
    keyboardType: keyboardType,
    private: private,
    textCapitalization: textCapitalization,
    inputFormatters: inputFormatters,
    valid: valid ?? (text) => text.isNotEmpty,
    extra: extra,
  ),
);

/// Owns its text controller, which must outlive the dialog's closing animation.
class _TextDialog extends StatefulWidget {
  const _TextDialog({
    required this.title,
    required this.action,
    required this.label,
    required this.initial,
    required this.maxLength,
    required this.keyboardType,
    required this.private,
    required this.textCapitalization,
    required this.inputFormatters,
    required this.valid,
    required this.extra,
  });

  final String title;
  final String action;
  final String? label;
  final String initial;
  final int? maxLength;
  final TextInputType? keyboardType;
  final bool private;
  final TextCapitalization textCapitalization;
  final List<TextInputFormatter>? inputFormatters;
  final bool Function(String text) valid;
  final (String, VoidCallback)? extra;

  @override
  State<_TextDialog> createState() => _TextDialogState();
}

class _TextDialogState extends State<_TextDialog> {
  late final _text = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(widget.title),
    content: TextField(
      controller: _text,
      autofocus: true,
      maxLength: widget.maxLength,
      keyboardType: widget.keyboardType,
      enableSuggestions: !widget.private,
      autocorrect: !widget.private,
      enableIMEPersonalizedLearning: !widget.private,
      textCapitalization: widget.textCapitalization,
      inputFormatters: widget.inputFormatters,
      decoration: InputDecoration(labelText: widget.label),
    ),
    actions: [
      if (widget.extra case (final label, final onPressed))
        TextButton(
          onPressed: () {
            Navigator.pop(context);
            onPressed();
          },
          child: Text(label),
        ),
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
      ),
      ListenableBuilder(
        listenable: _text,
        builder: (context, _) {
          final text = _text.text.trim();
          return FilledButton(
            onPressed: widget.valid(text) ? () => Navigator.pop(context, text) : null,
            child: Text(widget.action),
          );
        },
      ),
    ],
  );
}
