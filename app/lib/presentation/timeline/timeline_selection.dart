// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/mark.dart';
import '../../domain/models/repair.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/selection_summary.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../choices/choice_actions.dart';
import '../people/people_actions.dart';
import '../repair/repair_sheet.dart';

/// The timeline's selection chrome while [selecting]: the count at the top left and the
/// action sheet at the bottom, which slide in as selecting starts and out after (the
/// sliding selection bar). Fills the timeline's area; only the two take
/// touches.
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

/// "✕ N" floating at the top left while selecting, level with the date pill, as the
/// selection's count; tapping it clears the selection.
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
            message: 'Clear selection',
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
                    Text('$count', semanticsLabel: '$count selected', style: Theme.of(context).textTheme.titleSmall),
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

/// The selection sheet: every action in one row, and a line
/// on what the selection holds. Each action applies to the whole selection, then clears it.
class _SelectionSheet extends ConsumerWidget {
  const _SelectionSheet({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final summary = ref.watch(selectionSummaryProvider(scope)).value;
    final hidden = scope.kind == ScopeKind.hidden;
    final archived = scope.kind == ScopeKind.archived;
    final allFavorites = summary != null && summary.count > 0 && summary.favorites == summary.count;
    // Applies to what is selected now, then clears the selection.
    VoidCallback act(Future<void> Function(Set<String> ids) action) => () async {
      final selection = ref.read(selectionProvider(scope).notifier);
      await action(ref.read(selectionProvider(scope)));
      if (context.mounted) selection.clear();
    };
    return ActionSheet(
      actions: [
        if (scope.kind == ScopeKind.person)
          (
            icon: Icons.person_remove_outlined,
            label: 'Not ${_personName(ref, scope.key!) ?? 'them'}',
            onPressed: act((ids) => notThisPerson(context, ref, scope.key!, ids)),
          ),
        // Hidden items are neither shared nor saved to Downloads, which other apps can read.
        if (!hidden) ...[
          (
            icon: Icons.share_outlined,
            label: 'Share',
            onPressed: act((ids) => shareItems(context, ref, ids, originalBytes: summary?.bytes)),
          ),
          (icon: Icons.download_rounded, label: 'Save', onPressed: act((ids) => saveItems(context, ref, ids))),
          // Sets, not toggles (features 3.13): all favorites already, it unfavorites them.
          (
            icon: allFavorites ? Icons.favorite : Icons.favorite_border,
            label: allFavorites ? 'Unfavorite' : 'Favorite',
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.favorite, on: !allFavorites)),
          ),
          if (scope.kind == ScopeKind.album)
            (
              icon: Icons.remove_circle_outline,
              label: 'Remove',
              onPressed: act((ids) => removeFromAlbum(context, ref, scope.key!, ids)),
            )
          else
            (icon: Icons.library_add_outlined, label: 'Album', onPressed: act((ids) => addToAlbum(context, ref, ids))),
        ],
        (
          icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
          label: hidden ? 'Unhide' : 'Hide',
          onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.hidden, on: !hidden)),
        ),
        // Last but Repair, as in Google Photos.
        if (!hidden)
          (
            icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
            label: archived ? 'Unarchive' : 'Archive',
            onPressed: act((ids) => markWithUndo(context, ref, ids, Mark.archived, on: !archived)),
          ),
        (
          icon: Icons.sync_rounded,
          label: 'Repair…',
          onPressed: () async {
            final selection = ref.read(selectionProvider(scope).notifier);
            await showRepairSheet(context, target: ItemsTarget(ref.read(selectionProvider(scope))), title: 'Repair');
            if (context.mounted) selection.clear();
          },
        ),
      ],
      summary: summary == null ? null : _summary(summary),
    );
  }
}

/// Person [id]'s name, null until named.
String? _personName(WidgetRef ref, String id) =>
    ref.watch(peopleProvider.select((v) => v.value?.where((p) => p.id == id).firstOrNull?.name));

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

/// "3 items · 2 photos, 1 video · 48.2 MB · 30 Oct – 31 Oct 2026".
String _summary(SelectionSummary s) {
  String plural(int n, String one) => '$n $one${n == 1 ? '' : 's'}';
  final kinds = [if (s.photos > 0) plural(s.photos, 'photo'), if (s.videos > 0) plural(s.videos, 'video')];
  return [plural(s.count, 'item'), kinds.join(', '), formatBytes(s.bytes), formatDays(s.first, s.last)].join(' · ');
}
