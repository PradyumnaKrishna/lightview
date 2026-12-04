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

/// [from] is included, [until] excluded.
typedef DateFilter = ({DateTime from, DateTime until, String label});

/// A sheet's **Clear**, above its choices: pops `(null,)`, which the pickers give back
/// as "clear this filter", unlike null for a dismissed sheet.
class _ClearRow extends StatelessWidget {
  const _ClearRow({this.trailing});

  final Widget? trailing;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.symmetric(horizontal: Space.l),
    child: Row(
      mainAxisAlignment: MainAxisAlignment.end,
      spacing: Space.s,
      children: [
        AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => Navigator.pop(context, const (null,)),
          label: context.l10n.searchClear,
        ),
        ?trailing,
      ],
    ),
  );
}

/// `(name,)`, `(null,)` when the user chose Clear, or null when dismissed.
Future<(String?,)?> pickFacet(BuildContext context, {required FutureProvider<List<Facet>> facets, String? current}) =>
    showSheet<(String?,)>(
      context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const _ClearRow(),
          Flexible(
            child: Consumer(
              builder: (context, ref, _) => switch (ref.watch(facets)) {
                AsyncValue(value: final list?) when list.isEmpty => StateView.empty(
                  icon: Icons.search_off,
                  title: context.l10n.searchNothingToChoose,
                ),
                AsyncValue(value: final list?) => ListView(
                  shrinkWrap: true,
                  children: [
                    for (final f in list)
                      ListRow(
                        title: f.name,
                        trailing: Text('${f.count}'),
                        icon: f.name == current ? Icons.check : null,
                        onTap: () => Navigator.pop(context, (f.name,)),
                      ),
                  ],
                ),
                AsyncError() => StateView.error(title: context.l10n.searchNothingToChoose),
                _ => const StateView.loading(),
              },
            ),
          ),
        ],
      ),
    );

/// `(range,)`, `(null,)` when the user chose Clear, or null when dismissed.
Future<(DateFilter?,)?> pickDate(BuildContext context, {required List<int> years}) {
  final l10n = context.l10n;
  final now = DateTime.now();
  // Wall-clock days in UTC fields, as items' days are.
  final tomorrow = DateTime.utc(now.year, now.month, now.day + 1);
  DateFilter monthsBack(int months) {
    // The same day that many months back, or that month's last day: 31 March less a
    // month is 28 February, not 3 March.
    final lastDay = DateTime.utc(now.year, now.month - months + 1, 0).day;
    final from = DateTime.utc(now.year, now.month - months, now.day > lastDay ? lastDay : now.day);
    return (from: from, until: tomorrow, label: l10n.searchLastMonths(months));
  }

  return showSheet<(DateFilter?,)>(
    context,
    builder: (context) => ListView(
      shrinkWrap: true,
      children: [
        const _ClearRow(),
        for (final c in [
          monthsBack(1),
          monthsBack(3),
          monthsBack(9),
          for (final y in years) (from: DateTime.utc(y), until: DateTime.utc(y + 1), label: l10n.searchInYear(y)),
        ])
          ListRow(title: c.label, onTap: () => Navigator.pop(context, (c,))),
        ListRow(
          title: l10n.searchPickRange,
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
            Navigator.pop(context, ((from: from, until: until, label: _range(l10n, from, until)),));
          },
        ),
      ],
    ),
  );
}

/// `(types,)`, `(null,)` when the user chose Clear or applied none, or null when dismissed.
Future<(Set<SearchType>?,)?> pickTypes(BuildContext context, Set<SearchType> current) => showSheet<(Set<SearchType>?,)>(
  context,
  builder: (context) {
    final chosen = {...current};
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
                    label: searchTypeName(context.l10n, t),
                    selected: chosen.contains(t),
                    onSelected: (on) => setState(() => on ? chosen.add(t) : chosen.remove(t)),
                  ),
              ],
            ),
          ),
          _ClearRow(
            trailing: AppButton(onPressed: () => Navigator.pop(context, (chosen,)), label: context.l10n.searchApply),
          ),
        ],
      ),
    );
  },
);

String searchTypeName(AppLocalizations l10n, SearchType type) => l10n.searchTypeName(type.name);

String _range(AppLocalizations l10n, DateTime from, DateTime until) =>
    formatDays(l10n, from, until.subtract(const Duration(days: 1)));
