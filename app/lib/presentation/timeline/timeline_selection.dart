// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/mark.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/selection_summary.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/selection_provider.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../people/people_actions.dart';
import '../people/people_text.dart';
import '../repair/repair_sheet.dart';

class TimelineSelectionBars extends StatelessWidget {
  const TimelineSelectionBars({super.key, required this.scope, required this.selecting});

  final Scope scope;
  final bool selecting;

  /// How far below the top inset the count reaches, so a drag selecting under it scrolls.
  static const double countClearance = Space.s + _SelectionCount.height;

  @override
  Widget build(BuildContext context) => Stack(
    children: [
      Positioned(
        top: 0,
        left: 0,
        right: 0,
        child: _SlideIn(
          from: const Offset(0, -1),
          child: selecting ? _SelectionCount(scope: scope) : null,
        ),
      ),
      Positioned(
        left: 0,
        right: 0,
        bottom: 0,
        child: _SlideIn(
          from: const Offset(0, 1),
          child: selecting ? _SelectionSheet(scope: scope) : null,
        ),
      ),
    ],
  );
}

class _SelectionCount extends ConsumerWidget {
  const _SelectionCount({required this.scope});

  final Scope scope;

  static const double height = ControlSizes.compact;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(selectionProvider(scope)).length;
    return Align(
      alignment: Alignment.topLeft,
      child: Padding(
        padding: EdgeInsets.fromLTRB(Space.m, MediaQuery.paddingOf(context).top + Space.s, 0, 0),
        child: Material(
          color: context.palette.raised,
          shape: const StadiumBorder(),
          elevation: Elevations.floating,
          child: Tooltip(
            message: context.l10n.timelineClearSelection,
            child: InkWell(
              customBorder: const StadiumBorder(),
              onTap: ref.read(selectionProvider(scope).notifier).clear,
              child: Container(
                height: height,
                padding: const EdgeInsets.symmetric(horizontal: Space.m),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  spacing: Space.s,
                  children: [
                    const Icon(Icons.close_rounded, size: IconSizes.small),
                    Text(
                      '$count',
                      semanticsLabel: context.l10n.timelineSelectedCount(count),
                      style: Theme.of(context).textTheme.titleSmall,
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _SelectionSheet extends ConsumerWidget {
  const _SelectionSheet({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final summary = ref.watch(selectionSummaryProvider(scope)).value;
    final hidden = scope is HiddenScope;
    final archived = scope is ArchivedScope;
    final allFavorites = summary != null && summary.count > 0 && summary.favorites == summary.count;
    final count = summary?.count ?? 0;
    final onPhone = summary?.onPhone ?? 0;
    VoidCallback act(Future<void> Function(Set<String> ids) action) => () async {
      final selection = ref.read(selectionProvider(scope).notifier);
      await action(ref.read(selectionProvider(scope)));
      if (context.mounted) selection.clear();
    };
    return ActionSheet(
      actions: [
        if (scope case PersonScope(:final id))
          (
            icon: Icons.person_remove_outlined,
            label: l10n.timelineSelectionNotPerson(called(l10n, ref.watch(personProvider(id)))),
            onPressed: act((ids) => notThisPerson(context, ref, id, ids)),
          ),
        // Hidden items are neither shared nor saved to Downloads, which other apps can read.
        if (!hidden) ...[
          (
            icon: Icons.share_outlined,
            label: l10n.commonShare,
            onPressed: act((ids) => shareItems(context, ref, ids, originalBytes: summary?.bytes)),
          ),
          (icon: Icons.download_rounded, label: l10n.commonSave, onPressed: act((ids) => saveItems(context, ref, ids))),
          // Sets, not toggles: all favorites already, it unfavorites them.
          (
            icon: allFavorites ? Icons.favorite : Icons.favorite_border,
            label: allFavorites ? l10n.timelineSelectionUnfavorite : l10n.commonFavorite,
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.favorite, on: !allFavorites)),
          ),
        ],
        (
          icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
          label: hidden ? l10n.commonUnhide : l10n.commonHide,
          onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.hidden, on: !hidden)),
        ),
        // The phone's own go to Android's trash, the rest to the Archive; a mixed selection says how many each.
        if (!hidden && onPhone > 0)
          (
            icon: Icons.delete_outline_rounded,
            label: onPhone == count ? l10n.commonMoveToTrash : l10n.timelineSelectionTrashSome(onPhone),
            onPressed: act((ids) => moveToTrash(context, ref, ids)),
          ),
        if (!hidden && onPhone < count)
          (
            icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
            label: archived
                ? l10n.commonUnarchive
                : onPhone == 0
                ? l10n.commonArchive
                : l10n.timelineSelectionArchiveSome(count - onPhone),
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.archived, on: !archived)),
          ),
        (
          icon: Icons.sync_rounded,
          label: l10n.commonRepairMenu,
          onPressed: () async {
            final selection = ref.read(selectionProvider(scope).notifier);
            await showRepairSheet(
              context,
              ref,
              target: ItemsTarget(ref.read(selectionProvider(scope))),
              title: l10n.timelineSelectionRepairTitle,
            );
            if (context.mounted) selection.clear();
          },
        ),
      ],
      summary: summary == null ? null : _summary(l10n, summary),
    );
  }
}

class _SlideIn extends StatelessWidget {
  const _SlideIn({required this.from, required this.child});

  final Offset from;
  final Widget? child;

  @override
  Widget build(BuildContext context) => AnimatedSwitcher(
    duration: Motion.normal,
    switchInCurve: Motion.enter,
    switchOutCurve: Motion.exit,
    transitionBuilder: (child, animation) => SlideTransition(
      position: Tween(begin: from, end: Offset.zero).animate(animation),
      child: child,
    ),
    child: child ?? const SizedBox.shrink(),
  );
}

String _summary(AppLocalizations l10n, SelectionSummary s) {
  final kinds = [
    if (s.photos > 0) l10n.timelineSelectionPhotos(s.photos),
    if (s.videos > 0) l10n.timelineSelectionVideos(s.videos),
  ];
  return [
    l10n.timelineSelectionItems(s.count),
    kinds.join(', '),
    formatBytes(l10n, s.bytes),
    if (s.days case (:final first, :final last)) formatDays(l10n, first, last),
  ].join(' · ');
}
