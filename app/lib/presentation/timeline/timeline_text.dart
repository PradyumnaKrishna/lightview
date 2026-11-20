// SPDX-License-Identifier: GPL-3.0-or-later
/// Dates and tile labels shared by the timeline and the viewer.
library;

import '../../ui/format.dart';

const _months = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];

const _days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/// "October 2026".
String monthTitle(DateTime month) => '${_months[month.month - 1]} ${month.year}';

/// "Sat, Oct 31", with the year when it is not [thisYear]'s: day headers and the
/// scrubber's date pill.
String dayTitle(DateTime day, {required int thisYear}) {
  final text = '${_days[day.weekday - 1]}, ${_months[day.month - 1].substring(0, 3)} ${day.day}';
  return day.year == thisYear ? text : '$text, ${day.year}';
}

/// What a screen reader says for a tile: "Video, Sat, Oct 31, 09:14".
String tileLabel({required bool video, required DateTime at, required int thisYear}) =>
    '${video ? 'Video' : 'Photo'}, ${dayTitle(at, thisYear: thisYear)}, ${formatTime(at)}';

/// A video's length on its tile: "0:42", "12:05", "1:02:03".
String tileDuration(Duration d) {
  String two(int n) => n.toString().padLeft(2, '0');
  final h = d.inHours;
  final m = d.inMinutes % 60;
  final s = d.inSeconds % 60;
  return h > 0 ? '$h:${two(m)}:${two(s)}' : '$m:${two(s)}';
}
