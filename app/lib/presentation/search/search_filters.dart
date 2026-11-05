// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/search_query.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import 'search_strings.dart';

/// [from] is included, [until] excluded.
typedef DateFilter = ({DateTime from, DateTime until, String label});

/// Picks one place or camera from [facets], most items first; null when dismissed.
/// A set filter is cleared with its chip's ✕.
Future<String?> pickFacet(BuildContext context, {required FutureProvider<List<Facet>> facets, String? current}) =>
    showSheet<String>(
      context,
      builder: (context) => Consumer(
        builder: (context, ref, _) => switch (ref.watch(facets)) {
          AsyncData(value: final list) when list.isEmpty => const StateView.empty(
            icon: Icons.search_off,
            title: SearchStrings.noOptions,
          ),
          AsyncData(value: final list) => ListView(
            shrinkWrap: true,
            children: [
              for (final f in list)
                ListRow(
                  title: f.name,
                  trailing: Text('${f.count}'),
                  icon: f.name == current ? Icons.check : null,
                  onTap: () => Navigator.pop(context, f.name),
                ),
            ],
          ),
          AsyncError() => const StateView.error(title: SearchStrings.noOptions),
          _ => const StateView.loading(),
        },
      ),
    );

/// Picks a date range: the last months, a year with photos, or any range.
Future<DateFilter?> pickDate(BuildContext context, {required List<int> years}) {
  final now = DateTime.now();
  // Wall-clock days in UTC fields, as items' days are.
  final tomorrow = DateTime.utc(now.year, now.month, now.day + 1);
  DateFilter monthsBack(int months, String label) {
    // The same day that many months back, or that month's last day: 31 March less a
    // month is 28 February, not 3 March.
    final lastDay = DateTime.utc(now.year, now.month - months + 1, 0).day;
    final from = DateTime.utc(now.year, now.month - months, now.day > lastDay ? lastDay : now.day);
    return (from: from, until: tomorrow, label: label);
  }

  return showSheet<DateFilter>(
    context,
    builder: (context) => ListView(
      shrinkWrap: true,
      children: [
        for (final c in [
          monthsBack(1, SearchStrings.lastMonth),
          monthsBack(3, SearchStrings.last3Months),
          monthsBack(9, SearchStrings.last9Months),
          for (final y in years) (from: DateTime.utc(y), until: DateTime.utc(y + 1), label: SearchStrings.inYear(y)),
        ])
          ListRow(title: c.label, onTap: () => Navigator.pop(context, c)),
        ListRow(
          title: SearchStrings.pickRange,
          icon: Icons.date_range,
          onTap: () async {
            final range = await showDateRangePicker(
              context: context,
              firstDate: DateTime(years.isEmpty ? now.year : years.last),
              lastDate: now,
            );
            if (range == null || !context.mounted) return;
            final from = DateTime.utc(range.start.year, range.start.month, range.start.day);
            final until = DateTime.utc(range.end.year, range.end.month, range.end.day + 1);
            Navigator.pop(context, (from: from, until: until, label: SearchStrings.range(from, until)));
          },
        ),
      ],
    ),
  );
}

/// Picks several media types, applied together; an empty set clears the filter.
Future<Set<SearchType>?> pickTypes(BuildContext context, Set<SearchType> current) => showSheet<Set<SearchType>>(
  context,
  builder: (context) {
    final chosen = {...current};
    return StatefulBuilder(
      builder: (context, setState) => Padding(
        padding: const EdgeInsets.symmetric(horizontal: Space.l),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.end,
          spacing: Space.l,
          children: [
            Wrap(
              spacing: Space.s,
              runSpacing: Space.s,
              children: [
                for (final t in SearchType.values)
                  FilterPill(
                    label: SearchStrings.typeName(t),
                    selected: chosen.contains(t),
                    onSelected: (on) => setState(() => on ? chosen.add(t) : chosen.remove(t)),
                  ),
              ],
            ),
            FilledButton(onPressed: () => Navigator.pop(context, chosen), child: const Text(SearchStrings.apply)),
          ],
        ),
      ),
    );
  },
);
