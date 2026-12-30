// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/mark.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/trash_move.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/selection_provider.dart';
import '../../ui/components/action_pill.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/components/floating_pill.dart';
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
  static const double countClearance = Space.xs + minTouchTarget;

  @override
  Widget build(BuildContext context) => Stack(
    children: [
      Positioned(
        top: 0,
        left: 0,
        right: 0,
        child: Consumer(
          builder: (context, ref, _) {
            final count = ref.watch(selectionProvider(scope)).length;
            // In place, as the date and the menu beside it do.
            return AnimatedSwitcher(
              duration: Motion.normal,
              child: selecting ? _SelectionCount(scope: scope, count: count) : const SizedBox.shrink(),
            );
          },
        ),
      ),
      Positioned(
        left: 0,
        right: 0,
        bottom: 0,
        // It waits for the first summary, which decides its actions, so it rises with all of them in place.
        child: Consumer(
          builder: (context, ref, _) => _Rising(
            child: !selecting
                ? null
                : scope is TrashScope
                ? _TrashPill(scope: scope)
                : switch (ref.watch(selectionSummaryProvider(scope))) {
                    AsyncValue(value: final summary?) when summary.trashed == summary.count => _TrashPill(scope: scope),
                    AsyncValue(hasValue: true) => _SelectionSheet(scope: scope),
                    _ => null,
                  },
          ),
        ),
      ),
    ],
  );
}

class _SelectionCount extends ConsumerWidget {
  const _SelectionCount({required this.scope, required this.count});

  final Scope scope;

  /// Given rather than watched, so it keeps its number while it fades out.
  final int count;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Align(
      alignment: Alignment.topLeft,
      child: Padding(
        padding: EdgeInsets.fromLTRB(Space.s, MediaQuery.paddingOf(context).top + Space.xs, 0, 0),
        child: FloatingPill(
          icon: Icons.close_rounded,
          label: Text('$count', semanticsLabel: context.l10n.timelineSelectedCount(count)),
          tooltip: context.l10n.timelineClearSelection,
          onPressed: ref.read(selectionProvider(scope).notifier).clear,
        ),
      ),
    );
  }
}

class _TrashPill extends ConsumerWidget {
  const _TrashPill({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    VoidCallback move(TrashMove move) => () async {
      final selection = ref.read(selectionProvider(scope).notifier);
      final ids = ref.read(selectionProvider(scope));
      if (await moveToTrash(context, ref, ids, move: move) > 0 && context.mounted) selection.clear();
    };
    return ActionPill(
      named: true,
      actions: [
        PillAction(icon: Icons.restore_rounded, label: l10n.trashRestore, onPressed: move(TrashMove.restore)),
        PillAction(
          icon: Icons.delete_outline_rounded,
          label: l10n.commonDelete,
          onPressed: move(TrashMove.delete),
          destructive: true,
        ),
      ],
    );
  }
}

class _SelectionSheet extends ConsumerWidget {
  const _SelectionSheet({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    // While the next summary loads the sheet keeps the last, so nothing flickers between taps; what
    // depends on where the items are reads the summary of the selection as it is when tapped.
    final summary = ref.watch(selectionSummaryProvider(scope)).value;
    final hidden = scope is HiddenScope;
    final allFavorites = summary != null && summary.count > 0 && summary.favorites == summary.count;
    // The phone already holds its own originals, and their repairs have nothing kept to re-derive from.
    final fromDrive = summary != null && summary.onPhone < summary.count;
    // Cleared only once an action went ahead: a cancelled one keeps the selection to try again.
    VoidCallback act(Future<bool> Function(Set<String> ids) action) => () async {
      final selection = ref.read(selectionProvider(scope).notifier);
      if (await action(ref.read(selectionProvider(scope))) && context.mounted) selection.clear();
    };
    // Nothing else can be done with what is in the trash until it is back.
    if (summary != null && summary.trashed > 0) {
      return ActionSheet(
        actions: [
          (
            icon: Icons.restore_rounded,
            label: l10n.trashRestore,
            onPressed: act((ids) async => await moveToTrash(context, ref, ids, move: TrashMove.restore) > 0),
          ),
        ],
      );
    }
    return ActionSheet(
      actions: [
        if (scope case PersonScope(:final id))
          (
            icon: Icons.person_remove_outlined,
            label: l10n.timelineSelectionNotPerson(called(l10n, ref.watch(personProvider(id)))),
            onPressed: act((ids) => _done(notThisPerson(context, ref, id, ids))),
          ),
        if (scope case PersonScope(:final id) when summary?.count == 1)
          (
            icon: Icons.portrait_outlined,
            label: l10n.peopleUseAsCover,
            onPressed: act((ids) => _done(usePhotoAsCover(context, ref, id, ids.single))),
          ),
        // Hidden items are neither shared nor saved to Downloads, which other apps can read.
        if (!hidden) ...[
          (
            icon: Icons.share_outlined,
            label: l10n.commonShare,
            onPressed: act((ids) => shareItems(context, ref, ids, originalBytes: summary?.bytes)),
          ),
          // Sets, not toggles: all favorites already, it unfavorites them.
          (
            icon: allFavorites ? Icons.favorite : Icons.favorite_border,
            label: allFavorites ? l10n.timelineSelectionUnfavorite : l10n.commonFavorite,
            onPressed: act((ids) => _done(markWithUndo(context, ref, ids, Mark.favorite, on: !allFavorites))),
          ),
        ],
        (
          icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
          label: hidden ? l10n.commonUnhide : l10n.commonHide,
          onPressed: act((ids) => _done(markWithUndo(context, ref, ids, Mark.hidden, on: !hidden))),
        ),
        if (!hidden && summary != null) _removal(context, ref, summary, act),
        if (fromDrive && !hidden)
          (icon: Icons.download_rounded, label: l10n.commonSave, onPressed: act((ids) => saveItems(context, ref, ids))),
        if (fromDrive)
          (
            icon: Icons.sync_rounded,
            label: l10n.commonRepairMenu,
            onPressed: act(
              (ids) => showRepairSheet(context, ref, itemIds: ids, title: l10n.timelineSelectionRepairTitle),
            ),
          ),
      ],
    );
  }

  /// The phone's own go to Android's trash and Drive's to the Archive, so one action names where they go,
  /// and a selection holding both asks first. Named from [shown]; it acts on the selection as it is now.
  SheetAction _removal(
    BuildContext context,
    WidgetRef ref,
    SelectionSummary shown,
    VoidCallback Function(Future<bool> Function(Set<String> ids)) act,
  ) {
    final l10n = context.l10n;
    if (shown.archived == shown.count) {
      return (
        icon: Icons.unarchive_outlined,
        label: l10n.commonUnarchive,
        onPressed: act((ids) => _done(markWithUndo(context, ref, ids, Mark.archived, on: false))),
      );
    }
    Future<bool> remove(Set<String> ids) async {
      final now = await ref.read(selectionSummaryProvider(scope).future);
      if (now == null || !context.mounted) return false;
      if (now.onPhone == now.count) return await moveToTrash(context, ref, ids) > 0;
      if (now.onPhone == 0) return _done(markWithUndo(context, ref, ids, Mark.archived, on: true));
      return trashAndArchive(context, ref, ids, onPhone: now.onPhone);
    }

    final (icon, label) = shown.onPhone == shown.count
        ? (Icons.delete_outline_rounded, l10n.commonTrash)
        : shown.onPhone == 0
        ? (Icons.archive_outlined, l10n.commonArchive)
        : (Icons.delete_outline_rounded, l10n.timelineSelectionRemove);
    return (icon: icon, label: label, onPressed: act(remove));
  }
}

Future<bool> _done(Future<void> work) async {
  await work;
  return true;
}

class _Rising extends StatelessWidget {
  const _Rising({required this.child});

  final Widget? child;

  @override
  Widget build(BuildContext context) => AnimatedSwitcher(
    duration: Motion.normal,
    switchInCurve: Motion.enter,
    switchOutCurve: Motion.exit,
    transitionBuilder: (child, animation) => SlideTransition(
      position: Tween(begin: const Offset(0, 1), end: Offset.zero).animate(animation),
      child: child,
    ),
    child: child ?? const SizedBox.shrink(),
  );
}
