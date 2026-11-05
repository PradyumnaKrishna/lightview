// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// What a toast reports: something done, or something that went wrong.
enum ToastKind { info, error }

/// Shows [message] briefly above the bottom of the screen, replacing any toast already shown;
/// [action] adds one button, such as Undo.
void showToast(
  BuildContext context,
  String message, {
  ToastKind kind = ToastKind.info,
  (String label, VoidCallback onPressed)? action,
}) {
  final palette = context.palette;
  ScaffoldMessenger.of(context)
    ..hideCurrentSnackBar()
    ..showSnackBar(
      SnackBar(
        content: Text(message, style: TextStyle(color: kind == ToastKind.error ? palette.danger : palette.text)),
        backgroundColor: palette.raised,
        behavior: SnackBarBehavior.floating,
        action: action == null ? null : SnackBarAction(label: action.$1, onPressed: action.$2),
        shape: const StadiumBorder(),
        margin: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.xxl * 2),
      ),
    );
}
