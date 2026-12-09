// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';

/// What a filter sheet gave back: null when it was dismissed.
sealed class Picked {
  const Picked();
}

/// [picks] held in [mode] (the kind's own when null).
final class Chosen extends Picked {
  const Chosen(this.picks, {this.mode});
  final List<Pick> picks;
  final SearchMode? mode;
}

/// The marks sheet's: every mark [held], together, and every one [leftOut].
final class MarksChosen extends Picked {
  const MarksChosen({required this.held, required this.leftOut});
  final List<Pick> held;
  final List<Pick> leftOut;
}

/// The sheet's **Clear**.
final class Cleared extends Picked {
  const Cleared();
}

extension SearchKindLook on SearchKind {
  /// Its icon, and the [label] of the chip that opens its picker.
  ({IconData icon, String label}) look(AppLocalizations l10n) => switch (this) {
    SearchKind.person => (icon: Icons.person_outline, label: l10n.peopleTitle),
    SearchKind.place => (icon: Icons.place_outlined, label: l10n.searchPlace),
    SearchKind.dates => (icon: Icons.calendar_today_outlined, label: l10n.searchDate),
    SearchKind.camera => (icon: Icons.photo_camera_outlined, label: l10n.searchCamera),
    SearchKind.type => (icon: Icons.photo_library_outlined, label: l10n.searchType),
    SearchKind.mark => (icon: Icons.favorite_border, label: l10n.searchFavorites),
  };
}

/// How a filter is shown: its kind's icon, and its wording from [name], what the engine or a picker
/// calls it.
extension SearchFilterLook on SearchFilter {
  ({IconData icon, String name}) look(AppLocalizations l10n, String? name) => (
    icon: switch (this) {
      MarkFilter(mark: SearchMark.archived) => Icons.archive_outlined,
      _ => kind.look(l10n).icon,
    },
    name: switch (this) {
      PersonFilter() => name ?? l10n.peopleNotNamedYet,
      PlaceFilter(:final id) => name ?? id,
      CameraFilter(name: final camera) => camera,
      TypeFilter(:final type) => l10n.searchTypeName(type.name),
      MarkFilter(mark: SearchMark.favorite) => l10n.searchFavorites,
      MarkFilter(mark: SearchMark.archived) => l10n.searchArchived,
      DaysFilter(:final from, :final to) => _days(l10n, from, to),
      SeasonFilter(:final season, year: null) => l10n.searchSeason(season.name),
      SeasonFilter(:final season, :final year?) => l10n.searchSeasonOfYear(season.name, year),
      MonthFilter(:final month, year: null) => l10n.searchMonth(month.name),
      MonthFilter(:final month, :final year?) => l10n.searchMonthOfYear(month.name, year),
    },
  );
}

/// A year or a month when the days are a whole one, else the days.
String _days(AppLocalizations l10n, DateTime from, DateTime to) {
  final next = to.add(const Duration(days: 1));
  if (from.day == 1 && next.day == 1) {
    if (from.month == 1 && next == DateTime.utc(from.year + 1)) {
      return l10n.searchInYear(from.year);
    }
    if (next == DateTime.utc(from.year, from.month + 1)) return formatMonth(l10n, from);
  }
  return formatDays(l10n, from, to);
}

/// A sheet's **Clear**, above its choices, giving back [cleared].
class _ClearRow extends StatelessWidget {
  const _ClearRow({this.trailing, this.cleared = const Cleared()});

  final Widget? trailing;
  final Picked cleared;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: Space.l),
    child: Row(
      mainAxisAlignment: MainAxisAlignment.end,
      spacing: Space.s,
      children: [
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => Navigator.pop(context, cleared),
          label: context.l10n.searchClear,
        ),
        ?trailing,
      ],
    ),
  );
}

/// One of [facets]; [current] are the filters in force. With [among], only those it holds, named as
/// it names them: the namesakes some words name.
Future<Picked?> pickFacet(
  BuildContext context, {
  required FutureProvider<List<PickCount>> facets,
  required Set<SearchFilter> current,
  List<Pick>? among,
}) {
  final named = among == null ? null : {for (final p in among) p.value: p.label};
  return showSheet<Picked>(
    context,
    builder: (context) => Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const _ClearRow(),
        Flexible(
          child: Consumer(
            builder: (context, ref, _) => switch (ref.watch(facets)) {
              AsyncValue(value: final all?) => switch ([
                for (final (:pick, :count) in all)
                  if (named == null)
                    (pick: pick, count: count)
                  else if (named[pick.value] case final label?)
                    (pick: (value: pick.value, label: label), count: count),
              ]) {
                final list when list.isEmpty => StateView.empty(
                  icon: Icons.search_off,
                  title: context.l10n.searchNothingToChoose,
                ),
                final list => ListView(
                  shrinkWrap: true,
                  children: [
                    for (final (:pick, :count) in list)
                      ListRow(
                        title: pick.value.look(context.l10n, pick.label).name,
                        trailing: Text(context.l10n.searchPhotos(count)),
                        icon: current.contains(pick.value) ? Icons.check : null,
                        selected: current.contains(pick.value),
                        onTap: () => Navigator.pop(context, Chosen([pick])),
                      ),
                  ],
                ),
              },
              AsyncError() => StateView.error(title: context.l10n.searchNothingToChoose),
              _ => const StateView.loading(),
            },
          ),
        ),
      ],
    ),
  );
}

/// Days as a picker offers them: the last months, whole [years], or a range. Those of [current], the
/// filters in force, are marked.
Future<Picked?> pickDate(
  BuildContext context, {
  required FutureProvider<List<int>> years,
  required Set<SearchFilter> current,
}) {
  final l10n = context.l10n;
  final now = DateTime.now();
  // Wall-clock days in UTC fields, as items' days are.
  final today = DateTime.utc(now.year, now.month, now.day);
  (DaysFilter, String) monthsBack(int months) {
    // The same day that many months back, or that month's last day: 31 March less a
    // month is 28 February, not 3 March.
    final lastDay = DateTime.utc(now.year, now.month - months + 1, 0).day;
    final from = DateTime.utc(now.year, now.month - months, now.day > lastDay ? lastDay : now.day);
    return (DaysFilter(from, today), l10n.searchLastMonths(months));
  }

  Picked chosen(DaysFilter days) => Chosen([(value: days, label: null)]);

  return showSheet<Picked>(
    context,
    builder: (context) => Consumer(
      builder: (context, ref, _) {
        final known = ref.watch(years).value ?? const <int>[];
        return ListView(
          shrinkWrap: true,
          children: [
            const _ClearRow(),
            for (final (filter, label) in [
              monthsBack(1),
              monthsBack(3),
              monthsBack(9),
              for (final y in known) (DaysFilter(DateTime.utc(y), DateTime.utc(y, 12, 31)), l10n.searchInYear(y)),
            ])
              ListRow(
                title: label,
                icon: current.contains(filter) ? Icons.check : null,
                selected: current.contains(filter),
                onTap: () => Navigator.pop(context, chosen(filter)),
              ),
            ListRow(
              title: l10n.searchPickRange,
              icon: Icons.date_range,
              onTap: () async {
                final range = await showDateRangePicker(
                  context: context,
                  firstDate: DateTime(known.isEmpty ? now.year : known.last),
                  lastDate: now,
                );
                if (range == null || !context.mounted) return;
                Navigator.pop(
                  context,
                  chosen(
                    DaysFilter(
                      DateTime.utc(range.start.year, range.start.month, range.start.day),
                      DateTime.utc(range.end.year, range.end.month, range.end.day),
                    ),
                  ),
                );
              },
            ),
          ],
        );
      },
    ),
  );
}

/// Choosing none is the same as Clear.
Future<Picked?> pickTypes(BuildContext context, Set<SearchFilter> current) => showSheet<Picked>(
  context,
  builder: (context) {
    final chosen = {
      for (final t in SearchType.values)
        if (current.contains(TypeFilter(t))) t,
    };
    return StatefulBuilder(
      builder: (context, setState) => Column(
        mainAxisSize: MainAxisSize.min,
        spacing: Space.l,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.l),
            child: Wrap(
              spacing: Space.s,
              runSpacing: Space.s,
              children: [
                for (final t in SearchType.values)
                  FilterPill(
                    label: context.l10n.searchTypeName(t.name),
                    selected: chosen.contains(t),
                    onSelected: (on) => setState(() => on ? chosen.add(t) : chosen.remove(t)),
                  ),
              ],
            ),
          ),
          _ClearRow(
            trailing: AppButton(
              onPressed: () => Navigator.pop(
                context,
                chosen.isEmpty
                    ? const Cleared()
                    : Chosen([for (final t in chosen) (value: TypeFilter(t), label: null)]),
              ),
              label: context.l10n.searchApply,
            ),
          ),
        ],
      ),
    );
  },
);

/// Favorites to hold the photos to, and archived ones to hold them to or leave out; marks chosen
/// together hold together. [current] and [leftOut] are the marks in force and left out.
Future<Picked?> pickMarks(
  BuildContext context, {
  required Set<SearchFilter> current,
  required Set<SearchFilter> leftOut,
}) {
  const favorite = MarkFilter(SearchMark.favorite);
  const archived = MarkFilter(SearchMark.archived);
  Pick pick(MarkFilter mark) => (value: mark, label: null);
  return showSheet<Picked>(
    context,
    builder: (context) {
      final l10n = context.l10n;
      var favorites = current.contains(favorite);
      var archive = current.contains(archived)
          ? SearchMode.all
          : leftOut.contains(archived)
          ? SearchMode.none
          : null;
      return StatefulBuilder(
        builder: (context, setState) => Column(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.l,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Wrap(
                spacing: Space.s,
                runSpacing: Space.s,
                children: [
                  FilterPill(
                    icon: Icons.favorite_border,
                    label: l10n.searchFavorites,
                    selected: favorites,
                    onSelected: (on) => setState(() => favorites = on),
                  ),
                  for (final (mode, label) in [
                    (SearchMode.all, l10n.searchArchived),
                    (SearchMode.none, l10n.searchNotArchived),
                  ])
                    FilterPill(
                      icon: Icons.archive_outlined,
                      label: label,
                      selected: archive == mode,
                      onSelected: (on) => setState(() => archive = on ? mode : null),
                    ),
                ],
              ),
            ),
            _ClearRow(
              cleared: const MarksChosen(held: [], leftOut: []),
              trailing: AppButton(
                onPressed: () => Navigator.pop(
                  context,
                  MarksChosen(
                    held: [if (favorites) pick(favorite), if (archive == SearchMode.all) pick(archived)],
                    leftOut: [if (archive == SearchMode.none) pick(archived)],
                  ),
                ),
                label: l10n.searchApply,
              ),
            ),
          ],
        ),
      );
    },
  );
}
