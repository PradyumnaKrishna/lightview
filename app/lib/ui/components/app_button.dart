// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

enum ButtonEmphasis { primary, secondary, tonal, plain }

class AppButton extends StatelessWidget {
  const AppButton({
    super.key,
    required this.label,
    required this.onPressed,
    this.icon,
    this.emphasis = ButtonEmphasis.primary,
  });

  final String label;
  final VoidCallback? onPressed;
  final IconData? icon;
  final ButtonEmphasis emphasis;

  @override
  Widget build(BuildContext context) {
    final icon = this.icon == null ? null : Icon(this.icon);
    final text = Text(label);
    return switch (emphasis) {
      ButtonEmphasis.primary => FilledButton.icon(onPressed: onPressed, icon: icon, label: text),
      ButtonEmphasis.secondary => OutlinedButton.icon(onPressed: onPressed, icon: icon, label: text),
      // Material's tonal fill is the monochrome scheme's grey, which reads as disabled.
      ButtonEmphasis.tonal => FilledButton.tonalIcon(
        onPressed: onPressed,
        icon: icon,
        label: text,
        style: FilledButton.styleFrom(
          backgroundColor: Theme.of(context).colorScheme.primaryContainer,
          foregroundColor: Theme.of(context).colorScheme.primary,
        ),
      ),
      ButtonEmphasis.plain => TextButton.icon(onPressed: onPressed, icon: icon, label: text),
    };
  }
}
