// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/services.dart';
import 'package:intl/intl.dart';

import '../l10n/l10n.dart';

/// Decimal units, as phones and Drive show them, with three significant digits.
String formatBytes(AppLocalizations l10n, int bytes) {
  const units = ['b', 'kb', 'mb', 'gb', 'tb'];
  var value = bytes.toDouble();
  var unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit++;
  }
  return l10n.formatSize(unit == 0 || value >= 100 ? value.toStringAsFixed(0) : value.toStringAsFixed(1), units[unit]);
}

String formatCount(AppLocalizations l10n, int n) => _format('#,##0', l10n).format(n);

String formatDay(AppLocalizations l10n, DateTime d, {bool year = true}) =>
    _date(year ? 'd MMM y' : 'd MMM', l10n).format(d);

String formatDays(AppLocalizations l10n, DateTime first, DateTime last) {
  if (first == last) return formatDay(l10n, first);
  return l10n.formatDayRange(formatDay(l10n, first, year: first.year != last.year), formatDay(l10n, last));
}

String formatMonth(AppLocalizations l10n, DateTime month) => _date('MMMM y', l10n).format(month);

String formatWeekday(AppLocalizations l10n, DateTime day, {required int thisYear}) =>
    _date(day.year == thisYear ? 'EEE, d MMM' : 'EEE, d MMM y', l10n).format(day);

String formatTime(AppLocalizations l10n, DateTime at) => _date('HH:mm', l10n).format(at);

String formatDuration(Duration d) {
  String two(int n) => n.toString().padLeft(2, '0');
  final h = d.inHours;
  final m = d.inMinutes % 60;
  final s = d.inSeconds % 60;
  return h > 0 ? '$h:${two(m)}:${two(s)}' : '$m:${two(s)}';
}

String formatWhen(AppLocalizations l10n, DateTime at) {
  final now = DateTime.now();
  final time = formatTime(l10n, at);
  final days = DateTime(now.year, now.month, now.day).difference(DateTime(at.year, at.month, at.day)).inDays;
  return switch (days) {
    0 => l10n.formatWhenToday(time),
    1 => l10n.formatWhenYesterday(time),
    -1 => l10n.formatWhenTomorrow(time),
    _ => l10n.formatWhenOther(formatDay(l10n, at, year: at.year != now.year), time),
  };
}

String formatReason(Object error) => switch (error) {
  PlatformException(:final message?) => message,
  PlatformException(:final code) => code,
  _ => '$error',
};

// Timeline headers format a date per row while scrolling; parsing a pattern each time shows.
final _dates = <(String, String), DateFormat>{};
final _numbers = <(String, String), NumberFormat>{};

DateFormat _date(String pattern, AppLocalizations l10n) =>
    _dates.putIfAbsent((pattern, l10n.localeName), () => DateFormat(pattern, l10n.localeName));

NumberFormat _format(String pattern, AppLocalizations l10n) =>
    _numbers.putIfAbsent((pattern, l10n.localeName), () => NumberFormat(pattern, l10n.localeName));
