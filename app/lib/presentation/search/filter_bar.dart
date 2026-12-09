// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/photo_search.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/search_providers.dart';
import '../../ui/tokens.dart';
import '../people/faces.dart';
import 'search_chip.dart';
import 'search_filters.dart';

/// The chips in force, in [SearchKind]'s order, wrapping onto more lines rather than scrolling
/// sideways.
class FilterBar extends ConsumerWidget {
  const FilterBar({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final chips = ref.watch(searchProvider.select((s) => s.chips));
    final start = ref.watch(searchProvider.select((s) => s.view is SearchStart));
    if (start || chips.isEmpty) return const SizedBox.shrink();
    final controller = ref.read(searchProvider.notifier);
    final people = ref.watch(peopleByIdProvider);
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
      child: Wrap(
        spacing: Space.s,
        runSpacing: Space.s,
        children: [
          for (final kind in SearchKind.values)
            for (final chip in chips.where((c) => c.held.kind == kind))
              ChipView(
                chip: chip,
                people: people,
                onPressed: switch (chip) {
                  TypedChip(candidates: [_, ...]) => () => unawaited(_decide(context, ref, chip)),
                  TypedChip(state: ChipState.guessed) => () => unawaited(controller.confirm(chip)),
                  _ => null,
                },
                onRemove: () => unawaited(controller.remove(chip)),
              ),
        ],
      ),
    );
  }

  /// Which of the things [chip]'s words name alike they mean, in a short dialog.
  Future<void> _decide(BuildContext context, WidgetRef ref, TypedChip chip) async {
    final search = ref.read(searchProvider.notifier);
    final picked = await _whichMeaning(context, ref, chip);
    if (picked != null) await search.decide(chip, [picked]);
  }

  Future<Pick?> _whichMeaning(BuildContext context, WidgetRef ref, TypedChip chip) {
    final l10n = context.l10n;
    final people = ref.read(peopleByIdProvider);
    return showDialog<Pick>(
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
                onTap: () => Navigator.pop(context, c),
              ),
        ],
      ),
    );
  }
}
