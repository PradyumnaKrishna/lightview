// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';
import '../typography.dart';

/// Disabled while [onChanged] is null.
class SwitchRow extends StatelessWidget {
  const SwitchRow({
    super.key,
    required this.title,
    this.subtitle,
    this.leading,
    required this.value,
    required this.onChanged,
  });

  final String title;
  final String? subtitle;
  final Widget? leading;
  final bool value;
  final ValueChanged<bool>? onChanged;

  @override
  Widget build(BuildContext context) {
    final subtitle = this.subtitle;
    return SwitchListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
      value: value,
      onChanged: onChanged,
      secondary: leading,
      title: Text(title),
      subtitle: subtitle == null ? null : Text(subtitle, style: context.textStyles.muted),
    );
  }
}
