// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../l10n/l10n.dart';
import '../palette.dart';
import '../tokens.dart';

typedef MenuEntry = ({IconData icon, String label, VoidCallback onTap});

class OverflowMenu extends StatefulWidget {
  const OverflowMenu({super.key, required this.entries, this.trigger});

  final List<MenuEntry> entries;

  /// Built in place of the ⋮ button, given what opens the menu.
  final Widget Function(VoidCallback open)? trigger;

  @override
  State<OverflowMenu> createState() => _OverflowMenuState();
}

class _OverflowMenuState extends State<OverflowMenu> {
  final _button = GlobalKey<PopupMenuButtonState<void>>();

  @override
  Widget build(BuildContext context) => PopupMenuButton<void>(
    key: _button,
    icon: widget.trigger == null ? const Icon(Icons.more_vert) : null,
    tooltip: context.l10n.commonMore,
    itemBuilder: (context) => [
      for (final e in widget.entries)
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
    child: widget.trigger?.call(() => _button.currentState?.showButtonMenu()),
  );
}
