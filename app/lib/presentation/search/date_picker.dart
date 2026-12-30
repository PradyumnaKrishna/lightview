// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/media_item.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/search_providers.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/photo_card.dart';
import '../../ui/components/sheet.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../timeline/timeline_thumbnails.dart';
import 'range_picker.dart';
import 'search_filters.dart';

/// Days as a picker offers them: a range, the last months, or one of the newest years. Those of [current], the filters
/// in force, are marked.
Future<Picked?> pickDate(BuildContext context, {required Set<SearchFilter> current}) =>
    showSheet<Picked>(context, tall: true, builder: (context) => _DateSheet(current: current));

DaysFilter _wholeYear(int year) => DaysFilter(DateTime.utc(year), DateTime.utc(year, 12, 31));

Picked _chosen(DaysFilter days) => Chosen([(value: days, label: null)]);

/// Wall-clock days in UTC fields, as items' days are.
DateTime _today() {
  final now = DateTime.now();
  return DateTime.utc(now.year, now.month, now.day);
}

class _DateSheet extends StatefulWidget {
  const _DateSheet({required this.current});

  final Set<SearchFilter> current;

  @override
  State<_DateSheet> createState() => _DateSheetState();
}

class _DateSheetState extends State<_DateSheet> {
  bool _range = false;

  @override
  Widget build(BuildContext context) => AnimatedSize(
    duration: Motion.normal,
    curve: Motion.enter,
    alignment: Alignment.topCenter,
    child: SingleChildScrollView(
      child: _range
          ? RangePicker(
              current: widget.current.whereType<DaysFilter>().firstOrNull,
              today: _today(),
              onPicked: (days) => Navigator.pop(context, _chosen(days)),
            )
          : _Dates(current: widget.current, onRange: () => setState(() => _range = true)),
    ),
  );
}

class _Dates extends ConsumerWidget {
  const _Dates({required this.current, required this.onRange});

  final Set<SearchFilter> current;
  final VoidCallback onRange;

  static const _card = Size(108, 140);

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final today = _today();
    final months = {
      for (final m in const [1, 3, 9]) m: DaysFilter.lastMonths(m, today),
    };
    final years = ref.watch(recentYearsProvider).value;
    final offered = {...months.values, ...?years?.map((y) => _wholeYear(y.year))};
    void pick(DaysFilter days) => Navigator.pop(context, _chosen(days));
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        FilterSheetHeader(
          title: l10n.searchDate,
          action: l10n.searchClear,
          onAction: current.isEmpty ? null : () => Navigator.pop(context, const Cleared()),
        ),
        SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: Row(
            spacing: Space.s,
            children: [
              FilterPill(
                icon: Icons.date_range,
                label: l10n.searchPickRange,
                selected: years != null && current.any((f) => f is DaysFilter && !offered.contains(f)),
                onSelected: (_) => onRange(),
              ),
              for (final MapEntry(key: count, value: days) in months.entries)
                FilterPill(
                  label: l10n.searchLastMonths(count),
                  selected: current.contains(days),
                  onSelected: (_) => pick(days),
                ),
            ],
          ),
        ),
        if (years != null && years.isNotEmpty)
          SizedBox(
            height: _card.height + 2 * Space.m,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.m),
              itemCount: years.length,
              separatorBuilder: (_, _) => const SizedBox(width: Space.s),
              itemBuilder: (context, i) {
                final (:year, :cover) = years[i];
                final days = _wholeYear(year);
                return SizedBox(
                  width: _card.width,
                  child: PhotoCard(
                    picture: _Cover(cover),
                    title: '$year',
                    selected: current.contains(days),
                    onTap: () => pick(days),
                  ),
                );
              },
            ),
          ),
      ],
    );
  }
}

class _Cover extends ConsumerWidget {
  const _Cover(this.item);

  final MediaItem? item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = this.item;
    final image = item == null
        ? null
        : tileThumbnail(
            item,
            _Dates._card.height,
            MediaQuery.devicePixelRatioOf(context),
            ref.read(libraryClientProvider).phoneThumbnail,
          );
    final empty = ColoredBox(color: context.palette.placeholder);
    return image == null ? empty : Image(image: image, fit: BoxFit.cover, errorBuilder: (_, _, _) => empty);
  }
}
