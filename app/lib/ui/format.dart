// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/services.dart';

/// A size in decimal units, as phones and Drive show them, with three significant
/// digits: "48.2 MB", "200 MB", "1.4 GB".
String formatBytes(int bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  var value = bytes.toDouble();
  var unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit++;
  }
  return '${unit == 0 || value >= 100 ? value.toStringAsFixed(0) : value.toStringAsFixed(1)} ${units[unit]}';
}

/// A count with thousands separators: "15,702".
String formatCount(int n) => n.toString().replaceAllMapped(RegExp(r'\B(?=(\d{3})+$)'), (_) => ',');

const _months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/// "30 Oct 2026", or "30 Oct" without [year].
String formatDay(DateTime d, {bool year = true}) => '${d.day} ${_months[d.month - 1]}${year ? ' ${d.year}' : ''}';

/// "30 Oct – 31 Oct 2026", one day alone, or both years when they differ.
String formatDays(DateTime first, DateTime last) {
  if (first == last) return formatDay(first);
  return '${formatDay(first, year: first.year != last.year)} – ${formatDay(last)}';
}

/// "09:14".
String formatTime(DateTime at) => '${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';

/// A video's length in minutes and seconds: "1:05".
String formatLength(Duration d) => '${d.inMinutes}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';

/// A moment near now: "today 09:12", "yesterday 18:40", "tomorrow 07:00", "3 Nov 18:40".
String formatWhen(DateTime at) {
  final now = DateTime.now();
  final time = formatTime(at);
  final days = DateTime(now.year, now.month, now.day).difference(DateTime(at.year, at.month, at.day)).inDays;
  return switch (days) {
    0 => 'today $time',
    1 => 'yesterday $time',
    -1 => 'tomorrow $time',
    _ => '${formatDay(at, year: at.year != now.year)} $time',
  };
}

String formatReason(Object error) => switch (error) {
  PlatformException(:final message?) => message,
  PlatformException(:final code) => code,
  _ => '$error',
};
