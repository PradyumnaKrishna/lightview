// SPDX-License-Identifier: GPL-3.0-or-later
//
// Adapted from Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/widgets/search/search_filter/search_filter_chip.dart,
// mobile/lib/widgets/search/search_filter/filter_bottom_sheet_scaffold.dart,
// mobile/lib/widgets/search/search_filter/media_type_picker.dart and
// mobile/lib/presentation/widgets/search/quick_date_picker.dart.
// Changes: plain widgets instead of hooks, English strings instead of translations,
// years offered only where the library has photos, and a list picker for cameras and
// places in place of Immich's make/model and country/state/city dropdowns.

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';

/// A filter in the row under the search field: its label until set, then its value.
class SearchFilterChip extends StatelessWidget {
  const SearchFilterChip({super.key, required this.label, required this.icon, required this.onTap, this.current});

  final String label;
  final IconData icon;
  final VoidCallback onTap;

  /// What the filter is set to, or null when it is not set.
  final String? current;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final set = current != null;
    return GestureDetector(
      onTap: onTap,
      child: Card(
        elevation: 0,
        color: set ? colors.secondaryContainer : null,
        shape: StadiumBorder(side: BorderSide(color: set ? colors.secondaryContainer : colors.outline.withAlpha(15))),
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 2, horizontal: 14),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(icon, size: 18),
              const SizedBox(width: 4),
              Text(current ?? label, style: TextStyle(color: colors.onSecondaryContainer)),
            ],
          ),
        ),
      ),
    );
  }
}

/// A filter's bottom sheet: a title, its picker, and Clear (plus Apply when the picker
/// does not apply on its own).
class FilterBottomSheetScaffold extends StatelessWidget {
  const FilterBottomSheetScaffold({
    super.key,
    required this.title,
    required this.child,
    required this.onClear,
    this.onApply,
    this.expanded = false,
  });

  final String title;
  final Widget child;
  final VoidCallback onClear;
  final VoidCallback? onApply;

  /// Lets a long list fill the sheet and scroll.
  final bool expanded;

  @override
  Widget build(BuildContext context) {
    final onApply = this.onApply;
    return SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Padding(
            padding: const EdgeInsets.all(16),
            child: Text(title, style: Theme.of(context).textTheme.headlineSmall),
          ),
          if (expanded) Flexible(child: child) else child,
          Padding(
            padding: const EdgeInsets.all(8),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.end,
              children: [
                OutlinedButton(
                  onPressed: () {
                    onClear();
                    Navigator.of(context).pop();
                  },
                  child: const Text('Clear'),
                ),
                if (onApply != null) ...[
                  const SizedBox(width: 8),
                  ElevatedButton(
                    onPressed: () {
                      onApply();
                      Navigator.of(context).pop();
                    },
                    child: const Text('Apply'),
                  ),
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// A date filter: recent months, a year, or a custom range.
sealed class DateFilter {
  const DateFilter();

  /// Inclusive local dates, as of [now].
  DateTimeRange<DateTime> range(DateTime now);

  /// What the chip shows.
  String label(BuildContext context);
}

class RecentMonthsFilter extends DateFilter {
  const RecentMonthsFilter(this.months);

  final int months;

  @override
  DateTimeRange<DateTime> range(DateTime now) =>
      // DateTime's constructor handles month underflow.
      DateTimeRange(start: DateTime(now.year, now.month - months, 1), end: now);

  @override
  String label(BuildContext context) => months == 1 ? 'Last month' : 'Last $months months';
}

class YearFilter extends DateFilter {
  const YearFilter(this.year);

  final int year;

  @override
  DateTimeRange<DateTime> range(DateTime now) =>
      DateTimeRange(start: DateTime(year), end: now.year == year ? now : DateTime(year, 12, 31));

  @override
  String label(BuildContext context) => 'In $year';
}

class CustomDateFilter extends DateFilter {
  const CustomDateFilter(this.start, this.end);

  final DateTime start;
  final DateTime end;

  @override
  DateTimeRange<DateTime> range(DateTime now) => DateTimeRange(start: start, end: end);

  @override
  String label(BuildContext context) {
    final l = MaterialLocalizations.of(context);
    return DateUtils.isSameDay(start, end)
        ? l.formatMediumDate(start)
        : '${l.formatMediumDate(start)} – ${l.formatMediumDate(end)}';
  }
}

enum _QuickDate { lastMonth, last3Months, last9Months, year, custom }

/// Quick date choices, as Immich offers them: the last 1, 3 or 9 months, a year, or a
/// custom range (which opens the full date picker through [onRequestPicker]).
class QuickDatePicker extends StatelessWidget {
  const QuickDatePicker({
    super.key,
    required this.current,
    required this.years,
    required this.onSelect,
    required this.onRequestPicker,
  });

  final DateFilter? current;

  /// Years the library has photos in, newest first.
  final List<int> years;
  final ValueChanged<DateFilter> onSelect;
  final VoidCallback onRequestPicker;

  _QuickDate? get _selection => switch (current) {
    RecentMonthsFilter(months: 1) => _QuickDate.lastMonth,
    RecentMonthsFilter(months: 3) => _QuickDate.last3Months,
    RecentMonthsFilter(months: 9) => _QuickDate.last9Months,
    YearFilter() => _QuickDate.year,
    CustomDateFilter() || RecentMonthsFilter() => _QuickDate.custom,
    null => null,
  };

  int get _year => switch (current) {
    YearFilter(:final year) => year,
    _ => years.firstOrNull ?? DateTime.now().year,
  };

  @override
  Widget build(BuildContext context) {
    final current = this.current;
    return SingleChildScrollView(
      child: RadioGroup<_QuickDate>(
        groupValue: _selection,
        onChanged: (value) => switch (value) {
          _QuickDate.lastMonth => onSelect(const RecentMonthsFilter(1)),
          _QuickDate.last3Months => onSelect(const RecentMonthsFilter(3)),
          _QuickDate.last9Months => onSelect(const RecentMonthsFilter(9)),
          _QuickDate.year => onSelect(YearFilter(_year)),
          _QuickDate.custom || null => onRequestPicker(),
        },
        child: Column(
          children: [
            const RadioListTile(title: Text('Last month'), value: _QuickDate.lastMonth, toggleable: true),
            const RadioListTile(title: Text('Last 3 months'), value: _QuickDate.last3Months, toggleable: true),
            const RadioListTile(title: Text('Last 9 months'), value: _QuickDate.last9Months, toggleable: true),
            if (years.isNotEmpty)
              RadioListTile(
                value: _QuickDate.year,
                toggleable: true,
                title: Row(
                  children: [
                    const Text('In'),
                    const SizedBox(width: 15),
                    Expanded(
                      child: DropdownMenu<int>(
                        initialSelection: _year,
                        dropdownMenuEntries: [for (final y in years) DropdownMenuEntry(value: y, label: '$y')],
                        onSelected: (year) {
                          if (year != null) onSelect(YearFilter(year));
                        },
                      ),
                    ),
                  ],
                ),
              ),
            // Always opens the full picker, even when already chosen.
            InkWell(
              onTap: onRequestPicker,
              child: IgnorePointer(
                child: RadioListTile(
                  title: const Text('Pick a custom range'),
                  subtitle: current is CustomDateFilter ? Text(current.label(context)) : null,
                  secondary: current is CustomDateFilter ? const Icon(Icons.edit) : null,
                  value: _QuickDate.custom,
                  toggleable: true,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// The media types search offers, in the order listed.
const mediaTypes = [
  (MediaType.photo, 'Photos', Icons.photo_outlined),
  (MediaType.video, 'Videos', Icons.videocam_outlined),
  (MediaType.motionPhoto, 'Motion photos', Icons.motion_photos_on_outlined),
  (MediaType.livePhoto, 'Live Photos', Icons.motion_photos_auto_outlined),
  (MediaType.raw, 'RAW', Icons.raw_on_outlined),
  (MediaType.screenshot, 'Screenshots', Icons.screenshot_outlined),
  (MediaType.panorama, 'Panoramas', Icons.panorama_outlined),
];

/// How a media type is named in the picker and on its chip.
String mediaTypeLabel(MediaType type) => mediaTypes.firstWhere((t) => t.$1 == type).$2;

/// Any number of media types; [onChanged] receives the selection after every tap, and
/// the sheet's Apply runs the search.
class MediaTypePicker extends StatefulWidget {
  const MediaTypePicker({super.key, required this.initial, required this.onChanged});

  final Set<MediaType> initial;
  final ValueChanged<Set<MediaType>> onChanged;

  @override
  State<MediaTypePicker> createState() => _MediaTypePickerState();
}

class _MediaTypePickerState extends State<MediaTypePicker> {
  late final _picked = Set.of(widget.initial);

  @override
  Widget build(BuildContext context) => Column(
    children: [
      for (final (type, label, icon) in mediaTypes)
        CheckboxListTile(
          secondary: Icon(icon),
          title: Text(label),
          value: _picked.contains(type),
          onChanged: (on) {
            setState(() => on == true ? _picked.add(type) : _picked.remove(type));
            widget.onChanged(Set.of(_picked));
          },
        ),
    ],
  );
}

/// One choice from a list (a camera, a place); applies as soon as one is picked.
class ChoicePicker<T> extends StatelessWidget {
  const ChoicePicker({
    super.key,
    required this.choices,
    required this.label,
    required this.onSelect,
    this.current,
    this.subtitle,
    this.empty = 'Nothing to choose from yet.',
  });

  final List<T> choices;
  final T? current;
  final String Function(T) label;
  final String Function(T)? subtitle;
  final ValueChanged<T> onSelect;
  final String empty;

  @override
  Widget build(BuildContext context) {
    if (choices.isEmpty) return Padding(padding: const EdgeInsets.all(24), child: Text(empty));
    final subtitle = this.subtitle;
    return ListView(
      shrinkWrap: true,
      children: [
        for (final choice in choices)
          ListTile(
            title: Text(label(choice)),
            subtitle: subtitle == null ? null : Text(subtitle(choice)),
            selected: current != null && label(choice) == label(current as T),
            trailing: current != null && label(choice) == label(current as T) ? const Icon(Icons.check) : null,
            onTap: () => onSelect(choice),
          ),
      ],
    );
  }
}
