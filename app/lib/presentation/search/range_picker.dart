// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'search_filters.dart';

DateTime _firstOf(DateTime day) => DateTime.utc(day.year, day.month);

DateTime _lastOf(DateTime day) => DateTime.utc(day.year, day.month + 1, 0);

enum _Level { years, months, days }

/// From one month to another, or the same: a tap picks the first, the next the last, and one after that starts again.
/// Either end, tapped, opens its days in the months' place. One year or month shows at a time; its name, tapped, leads
/// up to the months or to every year.
class RangePicker extends ConsumerStatefulWidget {
  const RangePicker({super.key, required this.current, required this.today, required this.onPicked});

  final DaysFilter? current;
  final DateTime today;
  final ValueChanged<DaysFilter> onPicked;

  @override
  ConsumerState<RangePicker> createState() => _RangePickerState();
}

class _RangePickerState extends ConsumerState<RangePicker> {
  late DateTime? _from = widget.current?.from;

  /// Null while [_from]'s month is the only one picked.
  late DateTime? _to = widget.current?.to;

  /// In the year or the month on screen.
  late DateTime _shown = _reached(_from ?? widget.today);

  static const double _monthHeight = minTouchTarget + Space.s;

  _Level _level = _Level.months;

  /// Which end a day sets.
  bool _setsFrom = true;

  DaysFilter? get _picked => switch (_from) {
    final from? => DaysFilter(from, _to ?? _lastOf(from)),
    null => null,
  };

  DateTime _reached(DateTime day) => day.isAfter(widget.today) ? widget.today : day;

  void _pickMonth(DateTime month) => setState(() {
    final from = _from;
    if (from == null || _to != null) {
      _from = month;
      _to = null;
    } else {
      _from = month.isBefore(from) ? month : from;
      _to = _lastOf(month.isBefore(from) ? from : month);
    }
  });

  /// Sets the open end. Past the other one, it takes that along, so the range never turns round.
  void _pickDays(DateTime first, DateTime last) => setState(() {
    if (_setsFrom) {
      _from = first;
      if (_to!.isBefore(first)) _to = last;
    } else {
      _to = last;
      if (_from!.isAfter(last)) _from = first;
    }
  });

  void _open(_Level level, {DateTime? at}) => setState(() {
    _level = level;
    _shown = at ?? _shown;
  });

  void _openDays(DaysFilter picked, {required bool from}) {
    if (_level == _Level.days && _setsFrom == from) return _open(_Level.months);
    _to = picked.to;
    _setsFrom = from;
    _open(_Level.days, at: _reached(from ? picked.from : picked.to));
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final picked = _picked;
    final exact = picked != null && (picked.from.day != 1 || picked.to != _lastOf(picked.to));
    String said(DateTime day) => exact ? formatDay(l10n, day) : formatShortMonth(l10n, day);
    final days = _level == _Level.days;
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        FilterSheetHeader(title: l10n.searchPickRange),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: IntrinsicHeight(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              spacing: Space.s,
              children: [
                Expanded(
                  child: _End(
                    title: l10n.searchRangeFrom,
                    day: picked == null ? null : said(picked.from),
                    without: l10n.searchRangeHint,
                    open: days && _setsFrom,
                    onTap: picked == null ? null : () => _openDays(picked, from: true),
                  ),
                ),
                Expanded(
                  child: _End(
                    title: l10n.searchRangeTo,
                    day: _to == null ? null : said(picked!.to),
                    without: l10n.searchRangeSameMonth,
                    open: days && !_setsFrom,
                    onTap: picked == null ? null : () => _openDays(picked, from: false),
                  ),
                ),
              ],
            ),
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
          child: _pages(context),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: OverflowBar(
            alignment: days ? MainAxisAlignment.spaceBetween : MainAxisAlignment.end,
            overflowAlignment: OverflowBarAlignment.end,
            children: [
              if (days)
                AppButton(
                  emphasis: ButtonEmphasis.plain,
                  label: l10n.searchWholeMonth,
                  onPressed: () => _pickDays(_firstOf(_shown), _lastOf(_shown)),
                ),
              AppButton(label: l10n.searchApply, onPressed: picked == null ? null : () => widget.onPicked(picked)),
            ],
          ),
        ),
      ],
    );
  }

  Widget _pages(BuildContext context) {
    final l10n = context.l10n;
    final today = widget.today;
    final known = ref.watch(yearsProvider).value ?? const [];
    final oldest = [today.year, _shown.year, if (known.isNotEmpty) known.last.year].reduce(min);
    switch (_level) {
      case _Level.years:
        return Column(
          children: [
            _Heading(title: l10n.searchRangeYear),
            _Grid(
              columns: 4,
              cells: [
                for (var year = today.year; year >= oldest; year--)
                  _Cell(
                    text: '$year',
                    band: year == _shown.year ? BorderRadius.circular(Radii.m) : null,
                    onTap: () => _open(_Level.months, at: _reached(DateTime.utc(year, _shown.month))),
                  ),
              ],
            ),
          ],
        );
      case _Level.months:
        return _Pager(
          key: const ValueKey(_Level.months),
          title: '${_shown.year}',
          onTitle: () => _open(_Level.years),
          page: today.year - _shown.year,
          count: today.year - oldest + 1,
          onPage: (page) => setState(() => _shown = _reached(DateTime.utc(today.year - page, _shown.month))),
          height: 3 * _monthHeight,
          builder: (context, page) => _Grid(
            columns: 4,
            rowHeight: _monthHeight,
            cells: [
              for (var m = 1; m <= 12; m++)
                if (DateTime.utc(today.year - page, m) case final month)
                  _cell(
                    month,
                    _lastOf(month),
                    text: formatMonthName(l10n, month),
                    label: formatMonth(l10n, month),
                    startsRow: m % 4 == 1,
                    endsRow: m % 4 == 0,
                    onTap: () => _pickMonth(month),
                  ),
            ],
          ),
        );
      case _Level.days:
        final texts = MaterialLocalizations.of(context);
        final weekdays = MediaQuery.textScalerOf(context).scale(Space.l) + Space.s;
        return _Pager(
          key: ValueKey(_setsFrom),
          title: formatMonth(l10n, _shown),
          onTitle: () => _open(_Level.months),
          page: (today.year - _shown.year) * 12 + today.month - _shown.month,
          count: (today.year - oldest) * 12 + today.month,
          onPage: (page) => setState(() => _shown = DateTime.utc(today.year, today.month - page)),
          // Six weeks for every month, so what is below stays where it is.
          height: weekdays + 6 * minTouchTarget,
          builder: (context, page) {
            final month = DateTime.utc(today.year, today.month - page);
            final before = (month.weekday - texts.firstDayOfWeekIndex) % 7;
            final length = _lastOf(month).day;
            return Column(
              children: [
                SizedBox(
                  height: weekdays,
                  child: ExcludeSemantics(
                    child: Row(
                      children: [
                        for (var i = 0; i < 7; i++)
                          Expanded(
                            child: Text(
                              texts.narrowWeekdays[(texts.firstDayOfWeekIndex + i) % 7],
                              textAlign: TextAlign.center,
                              style: Theme.of(context).textTheme.labelSmall?.copyWith(color: context.palette.muted),
                            ),
                          ),
                      ],
                    ),
                  ),
                ),
                _Grid(
                  columns: 7,
                  cells: [
                    for (var i = 0; i < before; i++) const SizedBox.shrink(),
                    for (var d = 1; d <= length; d++)
                      if (DateTime.utc(month.year, month.month, d) case final day)
                        _cell(
                          day,
                          day,
                          text: '$d',
                          label: formatDay(l10n, day),
                          startsRow: d == 1 || (before + d) % 7 == 1,
                          endsRow: d == length || (before + d) % 7 == 0,
                          onTap: () => _pickDays(day, day),
                        ),
                  ],
                ),
              ],
            );
          },
        );
    }
  }

  /// The month or the day from [first] to [last], in the band of what is picked when it holds some of it. The band runs
  /// on under the two ends, and is round where it starts, where it stops and at a row's ends.
  Widget _cell(
    DateTime first,
    DateTime last, {
    required String text,
    required String label,
    required bool startsRow,
    required bool endsRow,
    required VoidCallback onTap,
  }) {
    final picked = _picked;
    bool holds(DateTime? day) => day != null && !day.isBefore(first) && !day.isAfter(last);
    final (from, to) = (holds(picked?.from), holds(picked?.to));
    Radius corner({required bool round}) => round ? const Radius.circular(Radii.m) : Radius.zero;
    return _Cell(
      text: text,
      label: label,
      end: from || to,
      band: picked == null || first.isAfter(picked.to) || last.isBefore(picked.from)
          ? null
          : BorderRadiusDirectional.horizontal(
              start: corner(round: from || startsRow),
              end: corner(round: to || endsRow),
            ),
      onTap: first.isAfter(widget.today) ? null : onTap,
    );
  }
}

/// One end of the range, its [day] or what goes [without] one.
class _End extends StatelessWidget {
  const _End({required this.title, required this.day, required this.without, required this.open, required this.onTap});

  final String title;
  final String? day;
  final String without;

  /// Its days are on screen.
  final bool open;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final shape = BorderRadius.circular(Radii.l);
    return Semantics(
      button: true,
      selected: open,
      enabled: onTap != null,
      liveRegion: true,
      label: '$title, ${day ?? without}',
      excludeSemantics: true,
      onTap: onTap,
      child: Material(
        color: palette.background,
        shape: RoundedRectangleBorder(
          borderRadius: shape,
          side: BorderSide(color: open ? palette.accent : Colors.transparent, width: 2),
        ),
        child: InkWell(
          onTap: onTap,
          borderRadius: shape,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: text.labelMedium?.copyWith(color: palette.muted)),
                Text(
                  day ?? without,
                  style: day == null ? text.bodyLarge?.copyWith(color: palette.muted) : text.titleMedium,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Pages under their heading, turned by a swipe or its arrows. They count back from the newest, so one keeps its number
/// when older years arrive.
class _Pager extends StatefulWidget {
  const _Pager({
    super.key,
    required this.title,
    required this.onTitle,
    required this.page,
    required this.count,
    required this.onPage,
    required this.height,
    required this.builder,
  });

  final String title;
  final VoidCallback onTitle;
  final int page;
  final int count;
  final ValueChanged<int> onPage;
  final double height;
  final Widget Function(BuildContext context, int page) builder;

  @override
  State<_Pager> createState() => _PagerState();
}

class _PagerState extends State<_Pager> {
  late final _controller = PageController(initialPage: widget.page);

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  void _turn(int page) => unawaited(_controller.animateToPage(page, duration: Motion.normal, curve: Motion.enter));

  @override
  Widget build(BuildContext context) {
    final page = widget.page;
    return Column(
      children: [
        _Heading(
          title: widget.title,
          onTitle: widget.onTitle,
          onEarlier: page < widget.count - 1 ? () => _turn(page + 1) : null,
          onLater: page > 0 ? () => _turn(page - 1) : null,
        ),
        SizedBox(
          height: widget.height,
          child: PageView.builder(
            controller: _controller,
            reverse: true,
            itemCount: widget.count,
            onPageChanged: widget.onPage,
            itemBuilder: widget.builder,
          ),
        ),
      ],
    );
  }
}

class _Heading extends StatelessWidget {
  const _Heading({required this.title, this.onTitle, this.onEarlier, this.onLater});

  final String title;
  final VoidCallback? onTitle;
  final VoidCallback? onEarlier;
  final VoidCallback? onLater;

  @override
  Widget build(BuildContext context) {
    final style = Theme.of(context).textTheme.titleLarge;
    return Row(
      children: [
        IconButton(
          icon: const Icon(Icons.chevron_left),
          tooltip: context.l10n.searchRangeEarlier,
          onPressed: onEarlier,
        ),
        Expanded(
          child: Semantics(
            liveRegion: true,
            child: Center(
              child: FittedBox(
                fit: BoxFit.scaleDown,
                child: onTitle == null
                    ? Text(title, style: style)
                    : TextButton.icon(
                        onPressed: onTitle,
                        style: TextButton.styleFrom(foregroundColor: context.palette.text, textStyle: style),
                        icon: Icon(Icons.arrow_drop_down, color: context.palette.muted),
                        iconAlignment: IconAlignment.end,
                        label: Text(title),
                      ),
              ),
            ),
          ),
        ),
        IconButton(icon: const Icon(Icons.chevron_right), tooltip: context.l10n.searchRangeLater, onPressed: onLater),
      ],
    );
  }
}

class _Grid extends StatelessWidget {
  const _Grid({required this.columns, this.rowHeight = minTouchTarget, required this.cells});

  final int columns;
  final double rowHeight;
  final List<Widget> cells;

  @override
  Widget build(BuildContext context) => Column(
    children: [
      for (var row = 0; row < cells.length; row += columns)
        SizedBox(
          height: rowHeight,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              for (var i = row; i < row + columns; i++)
                Expanded(child: i < cells.length ? cells[i] : const SizedBox.shrink()),
            ],
          ),
        ),
    ],
  );
}

class _Cell extends StatelessWidget {
  const _Cell({required this.text, this.label, this.end = false, this.band, required this.onTap});

  final String text;

  /// [text] when null.
  final String? label;

  /// The first of what is picked or the last.
  final bool end;

  /// The corners of its part of the band; null outside it.
  final BorderRadiusGeometry? band;

  /// Null for what is to come.
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final shape = BorderRadius.circular(Radii.m);
    return Semantics(
      button: true,
      selected: band != null,
      enabled: onTap != null,
      label: label ?? text,
      excludeSemantics: true,
      onTap: onTap,
      child: Stack(
        fit: StackFit.expand,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(vertical: Space.xs),
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: band == null ? null : Theme.of(context).colorScheme.secondaryContainer,
                borderRadius: band,
              ),
              child: DecoratedBox(
                decoration: BoxDecoration(color: end ? palette.accent : null, borderRadius: shape),
                child: Center(
                  child: Text(
                    text,
                    style: Theme.of(context).textTheme.bodyLarge?.copyWith(
                      height: 1,
                      color: end
                          ? palette.onAccent
                          : onTap == null
                          ? palette.text.withValues(alpha: Opacities.disabled)
                          : palette.text,
                    ),
                  ),
                ),
              ),
            ),
          ),
          Material(
            type: MaterialType.transparency,
            child: InkWell(onTap: onTap, borderRadius: shape),
          ),
        ],
      ),
    );
  }
}
