// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/photo_search.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/search_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/tokens.dart';
import 'people_picker.dart';
import 'search_chip.dart';
import 'search_filters.dart';

/// One row, scrolling sideways when it must. While no filter is in force, a labelled button for the kinds used most,
/// then **+ Filter** for the others; else the chips in force in [SearchKind]'s order, then **+ Filter** for any kind.
class FilterBar extends ConsumerWidget {
  const FilterBar({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final chips = ref.watch(searchProvider.select((s) => s.chips));
    final kinds = ref.watch(searchKindsProvider);
    final labelled = chips.isEmpty
        ? _labelled(kinds, wide: MediaQuery.sizeOf(context).width >= Breakpoints.medium)
        : const <SearchKind>[];
    final more = kinds.where((kind) => !labelled.contains(kind)).toList();
    final controller = ref.read(searchProvider.notifier);
    final people = ref.watch(peopleByIdProvider);
    final l10n = context.l10n;
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
      child: Row(
        spacing: Space.s,
        children: [
          for (final kind in labelled)
            if (kind.look(l10n) case (:final icon, :final label))
              FilterPill(
                icon: icon,
                label: label,
                selected: false,
                onSelected: (_) => unawaited(openFilter(context, ref, kind)),
              ),
          for (final kind in SearchKind.values)
            for (final chip in chips.where((c) => c.held.kind == kind))
              ChipView(
                chip: chip,
                people: people,
                // A picker sets only what photos hold, so it has nothing to show for what they leave out.
                onPressed: switch (chip) {
                  TypedChip(candidates: [_, ...]) => () => unawaited(_decide(context, ref, chip)),
                  TypedChip(state: ChipState.guessed) => () => unawaited(controller.confirm(chip)),
                  _ when chip.held.mode == SearchMode.none => null,
                  _ => () => unawaited(openFilter(context, ref, kind)),
                },
                onRemove: () => unawaited(controller.remove(chip)),
              ),
          if (more.isNotEmpty)
            ActionChip(
              avatar: const Icon(Icons.add, size: IconSizes.small),
              label: Text(l10n.searchFilter),
              labelPadding: FilterPill.labelPadding,
              shape: const StadiumBorder(),
              onPressed: () => unawaited(_addFilter(context, ref, more)),
            ),
        ],
      ),
    );
  }

  /// As many of [kinds] as fit a phone; without places, types take their spot.
  static List<SearchKind> _labelled(List<SearchKind> kinds, {required bool wide}) => [
    SearchKind.dates,
    if (kinds.contains(SearchKind.place)) SearchKind.place,
    SearchKind.mark,
    if (wide || !kinds.contains(SearchKind.place)) SearchKind.type,
  ];

  /// The kinds to filter by, in a dialog: a short list, then that kind's picker.
  Future<void> _addFilter(BuildContext context, WidgetRef ref, List<SearchKind> kinds) async {
    final l10n = context.l10n;
    final kind = await chooseOne(
      context,
      title: l10n.searchAddFilter,
      options: kinds,
      plain: true,
      label: (kind) => kind.look(l10n).label,
      icon: (kind) => kind.look(l10n).icon,
    );
    if (kind != null && context.mounted) await openFilter(context, ref, kind);
  }

  /// Which of the things [chip]'s words name alike they mean, in the picker of their kind, opened on
  /// them; a person and a month, in a short dialog.
  Future<void> _decide(BuildContext context, WidgetRef ref, TypedChip chip) async {
    final search = ref.read(searchProvider.notifier);
    final current = [
      if (!chip.undecided)
        for (final c in chip.candidates)
          if (chip.held.picks.any((p) => p.value == c.value)) c,
    ];
    final kinds = {for (final c in chip.candidates) c.value.kind};
    final picked = await switch (kinds.length == 1 ? kinds.single : null) {
      SearchKind.person => pickPeople(
        context,
        chosen: current,
        mode: chip.undecided ? SearchMode.any : chip.held.mode,
        query: chip.key,
        matching: chip.candidates,
      ),
      SearchKind.place => pickFacet(
        context,
        facets: placesProvider,
        current: {for (final c in current) c.value},
        among: chip.candidates,
      ),
      SearchKind.camera => pickFacet(
        context,
        facets: camerasProvider,
        current: {for (final c in current) c.value},
        among: chip.candidates,
      ),
      _ => _whichMeaning(context, ref, chip),
    };
    switch (picked) {
      case Chosen(:final picks, :final mode):
        await search.decide(chip, picks, mode: mode ?? SearchMode.any);
      case Cleared():
        await search.decide(chip, const []);
      case null:
    }
  }

  /// One of [chip]'s readings of different kinds: a person or a month.
  Future<Picked?> _whichMeaning(BuildContext context, WidgetRef ref, TypedChip chip) async {
    final l10n = context.l10n;
    final people = ref.read(peopleByIdProvider);
    final picked = await chooseOne(
      context,
      title: l10n.searchUndecidedWhich(chip.key),
      options: chip.candidates,
      current: chip.undecided
          ? null
          : chip.candidates.where((c) => chip.held.picks.any((p) => p.value == c.value)).firstOrNull,
      label: (c) => c.value.look(l10n, c.label).name,
      icon: (c) => c.value.look(l10n, c.label).icon,
      leading: (c) => switch (c.value) {
        PersonFilter(:final id) when people[id] != null => PersonFace(face: people[id]!.cover, size: FaceSizes.row),
        _ => null,
      },
    );
    return picked == null ? null : Chosen([picked]);
  }
}

/// [kind]'s picker, opened on what is in force, by hand or from the words.
Future<void> openFilter(BuildContext context, WidgetRef ref, SearchKind kind) async {
  final search = ref.read(searchProvider.notifier);
  final state = ref.read(searchProvider);
  final current = {for (final p in state.inForce(kind)) p.value};
  final picked = await switch (kind) {
    SearchKind.place => pickFacet(context, facets: placesProvider, current: current),
    SearchKind.camera => pickFacet(context, facets: camerasProvider, current: current),
    SearchKind.dates => pickDate(context, years: yearsProvider, current: current),
    SearchKind.type => pickTypes(context, current),
    SearchKind.person => pickPeople(context, chosen: state.inForce(kind), mode: state.modeOf(kind)),
    SearchKind.mark => pickMarks(context, current: current),
  };
  switch (picked) {
    case Chosen(:final picks, :final mode):
      await search.choose(kind, picks, mode: mode);
    case Cleared():
      await search.clear(kind);
    case null:
  }
}
