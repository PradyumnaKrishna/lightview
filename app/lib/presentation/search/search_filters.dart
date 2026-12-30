// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/choice_circle.dart';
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
    SearchKind.collection => (icon: Icons.bookmark_border, label: l10n.searchCollection),
  };
}

extension on SearchCollection {
  ({IconData icon, String label}) look(AppLocalizations l10n) => switch (this) {
    SearchCollection.favorites => (icon: Icons.favorite_border, label: l10n.libraryFavorites),
    SearchCollection.archive => (icon: Icons.archive_outlined, label: l10n.libraryArchive),
    SearchCollection.trash => (icon: Icons.delete_outline_rounded, label: l10n.trashTitle),
  };
}

extension on SearchType {
  IconData get icon => switch (this) {
    SearchType.photos => Icons.photo_outlined,
    SearchType.videos => Icons.videocam_outlined,
    SearchType.motionPhotos => Icons.motion_photos_on_outlined,
    SearchType.livePhotos => Icons.motion_photos_auto_outlined,
    SearchType.raw => Icons.raw_on_outlined,
    SearchType.screenshots => Icons.screenshot_outlined,
    SearchType.panoramas => Icons.panorama_outlined,
  };
}

/// How a filter is shown: its kind's icon, or a collection's own, and its wording from [name], what the engine or a picker
/// calls it.
extension SearchFilterLook on SearchFilter {
  ({IconData icon, String name}) look(AppLocalizations l10n, String? name) => (
    icon: switch (this) {
      CollectionFilter(:final collection) => collection.look(l10n).icon,
      _ => kind.look(l10n).icon,
    },
    name: switch (this) {
      PersonFilter() => name ?? l10n.peopleNotNamedYet,
      PlaceFilter(:final id) => name ?? id,
      CameraFilter(name: final camera) => name ?? camera,
      TypeFilter(:final type) => l10n.searchTypeName(type.name),
      CollectionFilter(:final collection) => collection.look(l10n).label,
      DaysFilter(:final from, :final to) => _days(l10n, from, to),
      SeasonFilter(:final season, year: null) => l10n.searchSeason(season.name),
      SeasonFilter(:final season, :final year?) => l10n.searchSeasonOfYear(season.name, year),
      MonthFilter(:final month, year: null) => l10n.searchMonth(month.name),
      MonthFilter(:final month, :final year?) => l10n.searchMonthOfYear(month.name, year),
    },
  );
}

/// Years or months when the days are whole ones, else the days.
String _days(AppLocalizations l10n, DateTime from, DateTime to) {
  final next = to.add(const Duration(days: 1));
  if (from.day != 1 || next.day != 1) return formatDays(l10n, from, to);
  if (from.month == 1 && next.month == 1) {
    return from.year == to.year ? l10n.searchInYear(from.year) : l10n.formatDayRange('${from.year}', '${to.year}');
  }
  return from.year == to.year && from.month == to.month ? formatMonth(l10n, from) : formatMonths(l10n, from, to);
}

/// A filter sheet's [title], and at its end one [action] when it has one, off with no [onAction].
class FilterSheetHeader extends StatelessWidget {
  const FilterSheetHeader({super.key, required this.title, this.action, this.onAction});

  final String title;
  final String? action;
  final VoidCallback? onAction;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(left: Space.l, right: Space.xs),
    child: ConstrainedBox(
      constraints: const BoxConstraints(minHeight: minTouchTarget),
      child: Row(
        children: [
          Expanded(child: Text(title, style: Theme.of(context).textTheme.titleMedium)),
          if (action case final action?) AppButton(emphasis: ButtonEmphasis.plain, label: action, onPressed: onAction),
        ],
      ),
    ),
  );
}

/// A sheet's **Clear**, giving back [Cleared], and its **Apply** when it has one.
class ClearRow extends StatelessWidget {
  const ClearRow({super.key, this.onApply});

  final VoidCallback? onApply;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: Space.l),
    child: Row(
      mainAxisAlignment: MainAxisAlignment.end,
      spacing: Space.s,
      children: [
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => Navigator.pop(context, const Cleared()),
          label: context.l10n.searchClear,
        ),
        if (onApply != null) AppButton(onPressed: onApply, label: context.l10n.searchApply),
      ],
    ),
  );
}

class NothingToChoose extends StatelessWidget {
  const NothingToChoose({super.key});

  @override
  Widget build(BuildContext context) =>
      StateView.empty(icon: Icons.search_off, title: context.l10n.searchNothingToChoose);
}

/// One place; [current] are the filters in force. With [among], only those it holds, named as it names them: the
/// namesakes some words name.
Future<Picked?> pickPlace(BuildContext context, {required Set<SearchFilter> current, List<Pick>? among}) {
  final named = among == null ? null : {for (final p in among) p.value: p.label};
  return showSheet<Picked>(
    context,
    builder: (context) => Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const ClearRow(),
        Flexible(
          child: Consumer(
            builder: (context, ref, _) => switch (ref.watch(placesProvider)) {
              AsyncValue(value: final all?) => switch ([
                for (final (:pick, :count) in all)
                  if (named == null)
                    (pick: pick, count: count)
                  else if (named[pick.value] case final label?)
                    (pick: (value: pick.value, label: label), count: count),
              ]) {
                final list when list.isEmpty => const NothingToChoose(),
                final list => ListView(
                  shrinkWrap: true,
                  children: [
                    for (final (:pick, :count) in list)
                      ListRow.radio(
                        title: pick.value.look(context.l10n, pick.label).name,
                        value: context.l10n.searchPhotos(count),
                        checked: current.contains(pick.value),
                        onTap: () => Navigator.pop(context, Chosen([pick])),
                      ),
                  ],
                ),
              },
              AsyncError() => const NothingToChoose(),
              _ => const StateView.loading(),
            },
          ),
        ),
      ],
    ),
  );
}

Future<Picked?> pickTypes(BuildContext context, Set<SearchFilter> current) => _pickSome(
  context,
  title: context.l10n.searchType,
  options: [
    for (final t in SearchType.values) (value: TypeFilter(t), icon: t.icon, label: context.l10n.searchTypeName(t.name)),
  ],
  current: current,
);

/// Any of [offered] to look in.
Future<Picked?> pickCollections(
  BuildContext context, {
  required List<SearchCollection> offered,
  required Set<SearchFilter> current,
}) => _pickSome(
  context,
  title: context.l10n.searchCollection,
  options: [
    for (final c in offered)
      if (c.look(context.l10n) case (:final icon, :final label)) (value: CollectionFilter(c), icon: icon, label: label),
  ],
  current: current,
);

/// Choosing none is the same as Clear.
Future<Picked?> _pickSome(
  BuildContext context, {
  required String title,
  required List<({SearchFilter value, IconData icon, String label})> options,
  required Set<SearchFilter> current,
}) => showSheet<Picked>(
  context,
  title: title,
  tall: true,
  builder: (context) {
    final chosen = {
      for (final o in options)
        if (current.contains(o.value)) o.value,
    };
    return StatefulBuilder(
      builder: (context, setState) => Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        spacing: Space.m,
        children: [
          Flexible(
            child: SingleChildScrollView(
              padding: const EdgeInsets.symmetric(horizontal: Space.m),
              child: ChoiceCircles(
                children: [
                  for (final o in options)
                    ChoiceCircle(
                      icon: o.icon,
                      label: o.label,
                      selected: chosen.contains(o.value),
                      onChanged: (on) => setState(() => on ? chosen.add(o.value) : chosen.remove(o.value)),
                    ),
                ],
              ),
            ),
          ),
          ClearRow(
            onApply: () => Navigator.pop(
              context,
              chosen.isEmpty ? const Cleared() : Chosen([for (final v in chosen) (value: v, label: null)]),
            ),
          ),
        ],
      ),
    );
  },
);
