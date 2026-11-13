// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';
import '../typography.dart';

/// A setting that is on or off: [title], an optional [subtitle] saying what it does, and a
/// switch at the end, laid out as a [ListRow]. Tapping anywhere on the row flips it.
/// Disabled while [onChanged] is null.
class SwitchRow extends StatelessWidget {
  const SwitchRow({super.key, required this.title, this.subtitle, required this.value, required this.onChanged});

  final String title;
  final String? subtitle;
  final bool value;
  final ValueChanged<bool>? onChanged;

  @override
  Widget build(BuildContext context) {
    final subtitle = this.subtitle;
    return SwitchListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
      value: value,
      onChanged: onChanged,
      title: Text(title),
      subtitle: subtitle == null ? null : Text(subtitle, style: context.textStyles.muted),
    );
  }
}
