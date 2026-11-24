// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

class FilterPill extends StatelessWidget {
  const FilterPill({
    super.key,
    required this.label,
    required this.selected,
    required this.onSelected,
    this.icon,
    this.leading,
    this.onDeleted,
  });

  final String label;
  final bool selected;
  final ValueChanged<bool> onSelected;
  final IconData? icon;

  final Widget? leading;

  /// With it, a selected pill shows ✕ to clear itself (the Material input-chip way).
  final VoidCallback? onDeleted;

  @override
  Widget build(BuildContext context) => FilterChip(
    label: Text(label),
    avatar: leading ?? (icon == null ? null : Icon(icon, size: IconSizes.small)),
    selected: selected,
    showCheckmark: false,
    shape: const StadiumBorder(),
    onSelected: onSelected,
    onDeleted: selected ? onDeleted : null,
  );
}
