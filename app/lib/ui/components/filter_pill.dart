// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

class FilterPill extends StatelessWidget {
  const FilterPill({super.key, required this.label, required this.selected, required this.onSelected, this.icon});

  final String label;
  final bool selected;
  final ValueChanged<bool> onSelected;
  final IconData? icon;

  /// A little tighter than Material's, so Search's row fits a phone.
  static const labelPadding = EdgeInsets.symmetric(horizontal: 6);

  @override
  Widget build(BuildContext context) => FilterChip(
    label: Text(label),
    avatar: icon == null ? null : Icon(icon, size: IconSizes.small),
    selected: selected,
    labelPadding: labelPadding,
    showCheckmark: false,
    shape: const StadiumBorder(),
    onSelected: onSelected,
  );
}
