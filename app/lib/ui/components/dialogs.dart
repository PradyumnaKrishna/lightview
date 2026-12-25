// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';
import 'list_row.dart';

/// [content] stands in for [message] where the dialog shows more than text. A [destructive] action
/// is red, the one look for every action that removes something.
Future<bool> confirm(
  BuildContext context, {
  required String title,
  String? message,
  Widget? content,
  required String action,
  bool destructive = false,
  bool dismissible = true,
}) async =>
    await askEither(
      context,
      title: title,
      message: message,
      content: content,
      action: action,
      destructive: destructive,
      dismissible: dismissible,
    ) ??
    false;

/// Null when dismissed, unlike [confirm]: for a question whose two answers both go on. Without
/// [dismissible], only the buttons close it.
Future<bool?> askEither(
  BuildContext context, {
  required String title,
  String? message,
  Widget? content,
  required String action,
  String? cancelLabel,
  bool destructive = false,
  bool dismissible = true,
}) => showDialog<bool>(
  context: context,
  barrierDismissible: dismissible,
  builder: (context) => AlertDialog(
    title: Text(title),
    content: content ?? (message == null ? null : Text(message)),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context, false),
        child: Text(cancelLabel ?? MaterialLocalizations.of(context).cancelButtonLabel),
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
);

/// One answer, OK unless [action] names it. Without [dismissible], only the button closes it.
Future<void> tell(
  BuildContext context, {
  required String title,
  String? message,
  Widget? content,
  String? action,
  bool dismissible = true,
}) => showDialog<void>(
  context: context,
  barrierDismissible: dismissible,
  builder: (context) => AlertDialog(
    title: Text(title),
    content: content ?? (message == null ? null : Text(message)),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: Text(action ?? MaterialLocalizations.of(context).okButtonLabel),
      ),
    ],
  ),
);

/// Tapping the [current] option closes and gives it back; with [plain], [current] is ignored. [leading]
/// stands in for [icon] where an option shows more than an icon, such as a face. A [destructive] option is red.
/// [message] says what choosing any of them does.
Future<T?> chooseOne<T>(
  BuildContext context, {
  required String title,
  String? message,
  required List<T> options,
  T? current,
  bool plain = false,
  required String Function(T option) label,
  String? Function(T option)? detail,
  IconData? Function(T option)? icon,
  Widget? Function(T option)? leading,
  bool Function(T option)? destructive,
}) => showDialog<T>(
  context: context,
  builder: (context) {
    final note = message == null
        ? null
        : Padding(
            padding: const EdgeInsets.fromLTRB(Space.xl, 0, Space.xl, Space.s),
            child: Text(message, style: context.textStyles.muted),
          );
    return AlertDialog(
      title: Text(title),
      scrollable: true,
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: plain
          ? Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                ?note,
                for (final option in options)
                  ListRow(
                    padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                    icon: icon?.call(option),
                    leading: leading?.call(option),
                    title: label(option),
                    subtitle: detail?.call(option),
                    destructive: destructive?.call(option) ?? false,
                    onTap: () => Navigator.pop(context, option),
                  ),
              ],
            )
          : Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                ?note,
                for (final option in options)
                  ListRow.radio(
                    padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                    icon: icon?.call(option),
                    leading: leading?.call(option),
                    title: label(option),
                    subtitle: detail?.call(option),
                    checked: option == current,
                    onTap: () => Navigator.pop(context, option),
                  ),
              ],
            ),
    );
  },
);

/// A removal to agree to, as the dialog's one choice; tapping outside leaves things as they are.
Future<bool> confirmRemoval(
  BuildContext context, {
  required String title,
  required String action,
  required String detail,
}) async =>
    await chooseOne(
      context,
      title: title,
      options: const [true],
      plain: true,
      label: (_) => action,
      detail: (_) => detail,
      destructive: (_) => true,
    ) ??
    false;

/// [private] keeps the text out of the keyboard's suggestions, autocorrection and learning.
Future<String?> askText(
  BuildContext context, {
  required String title,
  required String action,
  String? label,
  String initial = '',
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
