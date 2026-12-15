// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'late.dart';
import 'spinner.dart';

enum _Kind { loading, empty, error }

class StateView extends StatelessWidget {
  /// Without a title it shows only once the wait has lasted a moment, so quick content never
  /// flashes one.
  const StateView.loading({super.key, this.title = ''})
    : _kind = _Kind.loading,
      icon = null,
      message = null,
      action = null;

  const StateView.empty({super.key, required IconData this.icon, required this.title, this.message, this.action})
    : _kind = _Kind.empty;

  const StateView.error({super.key, required this.title, this.message, this.action})
    : _kind = _Kind.error,
      icon = Icons.error_outline;

  final _Kind _kind;
  final IconData? icon;
  final String title;
  final String? message;
  final Widget? action;

  @override
  Widget build(BuildContext context) {
    if (_kind == _Kind.loading && title.isEmpty) {
      return const SizedBox.expand(
        child: Late(
          child: Center(child: Spinner(size: IconSizes.large)),
        ),
      );
    }
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final message = this.message;
    final action = this.action;
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(Space.xxl),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (_kind == _Kind.loading)
              const Spinner(size: IconSizes.large)
            else
              Icon(icon, size: IconSizes.large, color: _kind == _Kind.error ? palette.danger : palette.muted),
            const SizedBox(height: Space.l),
            Text(title, style: text.titleMedium, textAlign: TextAlign.center),
            if (message != null) ...[
              const SizedBox(height: Space.s),
              Text(
                message,
                style: text.bodyMedium?.copyWith(color: palette.muted),
                textAlign: TextAlign.center,
              ),
            ],
            if (action != null) ...[const SizedBox(height: Space.xl), action],
          ],
        ),
      ),
    );
  }
}
