// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/folders_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/selection_provider.dart';
import '../../providers/smart_features_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/floating_pill.dart';
import '../../ui/components/nav_pill.dart';
import '../../ui/tokens.dart';

class HomeShell extends ConsumerStatefulWidget {
  const HomeShell({super.key, required this.shell});

  final StatefulNavigationShell shell;

  @override
  ConsumerState<HomeShell> createState() => _HomeShellState();
}

class _HomeShellState extends ConsumerState<HomeShell> {
  bool _warm = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) setState(() => _warm = true);
    });
  }

  @override
  Widget build(BuildContext context) {
    if (_warm) {
      // Kept subscribed after the first frame so Library, People and Folders open from warm
      // state without competing with the timeline's first paint on cold start.
      ref
        ..listen(smartFeaturesProvider, (_, _) {})
        ..listen(libraryFoldersProvider, (_, _) {});
      if (ref.watch(peopleOnProvider) == true) {
        ref.listen(peopleProvider, (_, _) {});
      }
    }
    final media = MediaQuery.of(context);
    final selecting = ref.watch(selectionProvider(timelineScope).select((s) => s.isNotEmpty));
    final pillTop = selecting ? 0.0 : Space.l + NavPill.height;
    return PopScope(
      canPop: widget.shell.currentIndex == 0,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) widget.shell.goBranch(0);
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
          child: widget.shell,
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
              curve: Motion.enter,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                spacing: Space.xxl,
                children: [
                  Flexible(
                    child: NavPill(
                      destinations: [
                        (icon: Icons.photo_outlined, label: context.l10n.shellPhotos),
                        (icon: Icons.photo_library_outlined, label: context.l10n.shellLibrary),
                      ],
                      selected: widget.shell.currentIndex,
                      onSelected: (i) => widget.shell.goBranch(i, initialLocation: i == widget.shell.currentIndex),
                    ),
                  ),
                  FloatingPill(
                    icon: Icons.search,
                    tooltip: context.l10n.shellSearch,
                    height: NavPill.height,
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
