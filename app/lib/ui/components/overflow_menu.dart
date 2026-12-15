// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../l10n/l10n.dart';
import '../palette.dart';
import '../tokens.dart';

typedef MenuEntry = ({IconData icon, String label, VoidCallback onTap});

class OverflowMenu extends StatelessWidget {
  const OverflowMenu({super.key, required this.entries});

  final List<MenuEntry> entries;

  @override
  Widget build(BuildContext context) => PopupMenuButton<void>(
    icon: const Icon(Icons.more_vert),
    tooltip: context.l10n.commonMore,
    itemBuilder: (context) => [
      for (final e in entries)
        PopupMenuItem(
          onTap: e.onTap,
          child: Row(
            spacing: Space.m,
            children: [
              // Set here: the menu inherits the icon colour of the bar it opens from, white in the viewer.
              Icon(e.icon, size: IconSizes.compact, color: context.palette.text),
              Flexible(child: Text(e.label)),
            ],
          ),
        ),
    ],
  );
}
