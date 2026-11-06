// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../providers/selection_provider.dart';
import '../../routing/routes.dart';
import '../../ui/components/nav_pill.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../search/search_strings.dart';

class HomeShell extends ConsumerWidget {
  const HomeShell({super.key, required this.shell});

  final StatefulNavigationShell shell;

  static const destinations = <NavDestination>[
    (icon: Icons.photo_outlined, label: 'Photos'),
    (icon: Icons.photo_library_outlined, label: 'Library'),
  ];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final media = MediaQuery.of(context);
    final selecting = ref.watch(selectionProvider(timelineScope)).isNotEmpty;
    final pillTop = selecting ? 0.0 : Space.l + NavPill.height;
    return PopScope(
      canPop: shell.currentIndex == 0,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) shell.goBranch(0);
      },
      child: _body(context, media, selecting, pillTop),
    );
  }

  Widget _body(BuildContext context, MediaQueryData media, bool selecting, double pillTop) {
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
          child: IgnorePointer(
            ignoring: selecting,
            child: AnimatedSlide(
              offset: selecting ? const Offset(0, 2) : Offset.zero,
              duration: Motion.normal,
              curve: Curves.easeOutCubic,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                spacing: Space.s,
                children: [
                  NavPill(
                    destinations: destinations,
                    selected: shell.currentIndex,
                    onSelected: (i) => shell.goBranch(i, initialLocation: i == shell.currentIndex),
                  ),
                  // Search beside the pill, a page of its own.
                  IconButton.filled(
                    icon: const Icon(Icons.search),
                    tooltip: SearchStrings.open,
                    style: IconButton.styleFrom(
                      backgroundColor: context.palette.raised,
                      foregroundColor: context.palette.text,
                      elevation: 3,
                      fixedSize: const Size.square(NavPill.height),
                    ),
                    onPressed: () => context.push(Routes.search),
                  ),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }
}
