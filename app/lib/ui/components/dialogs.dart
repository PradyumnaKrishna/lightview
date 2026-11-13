// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../palette.dart';
import '../tokens.dart';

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

/// Asks the user to pick one of [options], each named by [label] with an optional
/// [detail] under it; the pick, or null when dismissed.
///
/// With a [current] option, the options are radio rows with it marked, and tapping any
/// one closes the dialog, the current one included (which gives [current] back). Without
/// one, they are plain rows.
Future<T?> chooseOne<T>(
  BuildContext context, {
  required String title,
  required List<T> options,
  T? current,
  required String Function(T option) label,
  String? Function(T option)? detail,
}) => showDialog<T>(
  context: context,
  builder: (context) {
    Widget? subtitle(T option) => switch (detail?.call(option)) {
      final text? => Text(text),
      null => null,
    };
    return AlertDialog(
      title: Text(title),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: current == null
          ? Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (final option in options)
                  ListTile(
                    contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
                    title: Text(label(option)),
                    subtitle: subtitle(option),
                    onTap: () => Navigator.pop(context, option),
                  ),
              ],
            )
          : RadioGroup<T>(
              groupValue: current,
              // Toggleable, so tapping the current option gives null rather than nothing: it closes too.
              onChanged: (option) => Navigator.pop(context, option ?? current),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  for (final option in options)
                    RadioListTile<T>(
                      value: option,
                      toggleable: true,
                      title: Text(label(option)),
                      subtitle: subtitle(option),
                    ),
                ],
              ),
            ),
    );
  },
);

/// [private] keeps the text out of the keyboard's suggestions, autocorrection and learning.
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
  String? message,
  String? error,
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
    message: message,
    error: error,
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
    required this.message,
    required this.error,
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

  final String? message;

  final String? error;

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
    // Scrolls, so the message, field and link fit above the keyboard on a short screen.
    scrollable: true,
    title: Text(widget.title),
    content: Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (widget.message case final message?) ...[Text(message), const SizedBox(height: Space.m)],
        TextField(
          controller: _text,
          autofocus: true,
          maxLength: widget.maxLength,
          keyboardType: widget.keyboardType,
          enableSuggestions: !widget.private,
          autocorrect: !widget.private,
          enableIMEPersonalizedLearning: !widget.private,
          textCapitalization: widget.textCapitalization,
          inputFormatters: widget.inputFormatters,
          decoration: InputDecoration(labelText: widget.label, errorText: widget.error),
        ),
        if (widget.extra case (final label, final onPressed))
          TextButton(
            style: TextButton.styleFrom(padding: EdgeInsets.zero),
            onPressed: () {
              Navigator.pop(context);
              onPressed();
            },
            child: Text(label),
          ),
      ],
    ),
    actions: [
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
