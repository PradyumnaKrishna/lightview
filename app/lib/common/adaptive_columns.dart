// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// [children] in as many columns as fit at [minColumnWidth] each, up to [maxColumns]:
/// one column on a phone, two on a tablet. Children are read across, row by row,
/// so their order reads the same in either layout.
class AdaptiveColumns extends StatelessWidget {
  const AdaptiveColumns({super.key, required this.children, this.minColumnWidth = 300, this.maxColumns = 2});

  final List<Widget> children;
  final double minColumnWidth;
  final int maxColumns;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, constraints) {
      final columns = (constraints.maxWidth ~/ minColumnWidth).clamp(1, maxColumns);
      if (columns == 1) return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: children);
      return Column(
        children: [
          for (var start = 0; start < children.length; start += columns)
            IntrinsicHeight(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  for (var i = start; i < start + columns; i++)
                    Expanded(child: i < children.length ? children[i] : const SizedBox.shrink()),
                ],
              ),
            ),
        ],
      );
    },
  );
}
