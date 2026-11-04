// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../ui/components/nav_pill.dart';
import '../../ui/tokens.dart';

/// The home tabs, with the nav pill floating over them. Each tab keeps its own
/// navigation stack and scroll position.
class HomeShell extends StatelessWidget {
  const HomeShell({super.key, required this.shell});

  final StatefulNavigationShell shell;

  static const destinations = <NavDestination>[
    (icon: Icons.photo_outlined, label: 'Photos'),
    (icon: Icons.photo_library_outlined, label: 'Library'),
  ];

  @override
  Widget build(BuildContext context) {
    final media = MediaQuery.of(context);
    const pillTop = Space.l + NavPill.height;
    return Stack(
      children: [
        // The tabs see the pill as part of the bottom inset, so their safe areas and
        // scroll views keep content clear of it on any navigation bar.
        MediaQuery(
          data: media.copyWith(padding: media.padding.copyWith(bottom: media.padding.bottom + pillTop)),
          child: shell,
        ),
        Positioned(
          left: 0,
          right: 0,
          bottom: Space.l + media.padding.bottom,
          child: Center(
            child: NavPill(
              destinations: destinations,
              selected: shell.currentIndex,
              // Tapping the open tab again returns it to its first page.
              onSelected: (i) => shell.goBranch(i, initialLocation: i == shell.currentIndex),
            ),
          ),
        ),
      ],
    );
  }
}
