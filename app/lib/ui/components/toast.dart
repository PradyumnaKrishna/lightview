// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// What a toast reports: something done, or something that went wrong.
enum ToastKind { info, error }

/// Shows [message] briefly above the bottom of the screen, replacing any toast already shown.
void showToast(BuildContext context, String message, {ToastKind kind = ToastKind.info}) {
  final palette = context.palette;
  ScaffoldMessenger.of(context)
    ..hideCurrentSnackBar()
    ..showSnackBar(
      SnackBar(
        content: Text(message, style: TextStyle(color: kind == ToastKind.error ? palette.danger : palette.text)),
        backgroundColor: palette.raised,
        behavior: SnackBarBehavior.floating,
        shape: const StadiumBorder(),
        margin: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.xxl * 2),
      ),
    );
}
