// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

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
        ref
          ..listen(peopleProvider, (_, _) {})
          ..listen(questionsProvider, (_, _) {});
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
                // By the shortest side, so a phone on its side stays a phone.
                spacing: media.size.shortestSide < Breakpoints.medium ? Space.xl : Space.xxl,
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

/// The tabs' pages. The one opened appears over the one left, coming from its side of the pill, so there is always a
/// page to see.
class TabPages extends StatefulWidget {
  const TabPages({super.key, required this.index, required this.children});

  final int index;
  final List<Widget> children;

  @override
  State<TabPages> createState() => _TabPagesState();
}

class _TabPagesState extends State<TabPages> with SingleTickerProviderStateMixin {
  late final _opening = AnimationController(vsync: this, duration: Motion.normal, value: 1)
    ..addStatusListener((status) {
      if (status == AnimationStatus.completed) setState(() => _left = widget.index);
    });
  late final _shown = CurvedAnimation(parent: _opening, curve: Motion.enter);
  late int _left = widget.index;

  @override
  void didUpdateWidget(TabPages old) {
    super.didUpdateWidget(old);
    if (widget.index == old.index) return;
    _left = old.index;
    unawaited(_opening.forward(from: 0));
  }

  @override
  void dispose() {
    _shown.dispose();
    _opening.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final from = Tween(begin: Offset(0.08 * (widget.index - _left).sign, 0), end: Offset.zero).animate(_shown);
    return Stack(
      fit: StackFit.expand,
      children: [
        // The opened one last, so on top; keyed, so moving in the stack keeps its state.
        for (final i in [
          for (var i = 0; i < widget.children.length; i++)
            if (i != widget.index) i,
          widget.index,
        ])
          Offstage(
            key: ValueKey(i),
            offstage: i != widget.index && i != _left,
            child: TickerMode(
              enabled: i == widget.index,
              child: FadeTransition(
                opacity: i == widget.index ? _shown : kAlwaysCompleteAnimation,
                child: SlideTransition(
                  position: i == widget.index ? from : const AlwaysStoppedAnimation(Offset.zero),
                  child: widget.children[i],
                ),
              ),
            ),
          ),
      ],
    );
  }
}
