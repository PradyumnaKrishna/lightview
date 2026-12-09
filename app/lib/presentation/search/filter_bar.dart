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
import '../../ui/components/filter_pill.dart';
import '../../ui/tokens.dart';
import '../people/faces.dart';
import 'people_picker.dart';
import 'search_chip.dart';
import 'search_filters.dart';

/// Before a search, a labelled button per kind; after one, the chips in force in [SearchKind]'s
/// order, then **+ Filter** for another kind. Both wrap onto more lines rather than scroll sideways.
class FilterBar extends ConsumerWidget {
  const FilterBar({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final chips = ref.watch(searchProvider.select((s) => s.chips));
    final start = ref.watch(searchProvider.select((s) => s.view is SearchStart));
    final kinds = _kinds(ref.watch(peopleOnProvider) == true);
    final controller = ref.read(searchProvider.notifier);
    final people = ref.watch(peopleByIdProvider);
    final l10n = context.l10n;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
      child: Wrap(
        spacing: Space.s,
        runSpacing: Space.s,
        children: [
          if (start) ...[
            for (final kind in kinds)
              if (kind.look(l10n) case (:final icon, :final label))
                FilterPill(
                  icon: icon,
                  label: label,
                  selected: false,
                  onSelected: (_) => unawaited(openFilter(context, ref, kind)),
                ),
          ] else ...[
            for (final kind in SearchKind.values)
              for (final chip in chips.where((c) => c.held.kind == kind)) ...[
                ChipView(
                  chip: chip,
                  people: people,
                  // A picker sets what photos hold, and only Favorites' what they leave out.
                  onPressed: switch (chip) {
                    TypedChip(candidates: [_, ...]) => () => unawaited(_decide(context, ref, chip)),
                    TypedChip(state: ChipState.guessed) => () => unawaited(controller.confirm(chip)),
                    _ when chip.held.mode == SearchMode.none && kind != SearchKind.mark => null,
                    _ => () => unawaited(openFilter(context, ref, kind)),
                  },
                  onRemove: () => unawaited(controller.remove(chip)),
                ),
              ],
            ActionChip(
              avatar: const Icon(Icons.add, size: IconSizes.small),
              label: Text(l10n.searchFilter),
              shape: const StadiumBorder(),
              onPressed: () => unawaited(_addFilter(context, ref, kinds)),
            ),
          ],
        ],
      ),
    );
  }

  static List<SearchKind> _kinds(bool peopleOn) => [
    for (final kind in SearchKind.values)
      if (kind != SearchKind.person || peopleOn) kind,
  ];

  /// The kinds to filter by, in a dialog: a short list, then that kind's picker.
  Future<void> _addFilter(BuildContext context, WidgetRef ref, List<SearchKind> kinds) async {
    final l10n = context.l10n;
    final kind = await showDialog<SearchKind>(
      context: context,
      builder: (context) => SimpleDialog(
        title: Text(l10n.searchAddFilter),
        children: [
          for (final kind in kinds)
            if (kind.look(l10n) case (:final icon, :final label))
              ListTile(
                contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
                leading: Icon(icon),
                title: Text(label),
                onTap: () => Navigator.pop(context, kind),
              ),
        ],
      ),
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
      case MarksChosen() || null:
    }
  }

  /// One of [chip]'s readings of different kinds: a person or a month.
  Future<Picked?> _whichMeaning(BuildContext context, WidgetRef ref, TypedChip chip) {
    final l10n = context.l10n;
    final people = ref.read(peopleByIdProvider);
    return showDialog<Picked>(
      context: context,
      builder: (context) => SimpleDialog(
        title: Text(l10n.searchUndecidedWhich(chip.key)),
        children: [
          for (final c in chip.candidates)
            if (c.value.look(l10n, c.label) case (:final icon, name: final label))
              ListTile(
                contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
                leading: switch (c.value) {
                  PersonFilter(:final id) when people[id] != null => PersonFace(face: people[id]!.cover, size: 40),
                  _ => Icon(icon),
                },
                title: Text(label),
                selected: !chip.undecided && chip.held.picks.any((p) => p.value == c.value),
                onTap: () => Navigator.pop(context, Chosen([c])),
              ),
        ],
      ),
    );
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
    SearchKind.mark => pickMarks(context, current: current, leftOut: {for (final p in state.leftOut(kind)) p.value}),
  };
  switch (picked) {
    case Chosen(:final picks, :final mode):
      await search.choose(kind, picks, mode: mode);
    case MarksChosen(:final held, :final leftOut):
      await search.chooseMarks(held: held, leftOut: leftOut);
    case Cleared():
      await search.clear(kind);
    case null:
  }
}
