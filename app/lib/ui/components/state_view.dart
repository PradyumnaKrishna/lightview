// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A page's error title, above the engine's reason; [tryAgain] retries it.
const loadFailed = 'Couldn\'t load this';

const tryAgain = 'Try again';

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
    if (_kind == _Kind.loading && title.isEmpty) return const _LateSpinner();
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
              const CircularProgressIndicator()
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

class _LateSpinner extends StatefulWidget {
  const _LateSpinner();

  @override
  State<_LateSpinner> createState() => _LateSpinnerState();
}

class _LateSpinnerState extends State<_LateSpinner> {
  late final Timer _timer;
  bool _shown = false;

  @override
  void initState() {
    super.initState();
    _timer = Timer(const Duration(milliseconds: 400), () => setState(() => _shown = true));
  }

  @override
  void dispose() {
    _timer.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      _shown ? const Center(child: CircularProgressIndicator()) : const SizedBox.expand();
}
