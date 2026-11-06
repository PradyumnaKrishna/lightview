// SPDX-License-Identifier: GPL-3.0-or-later

/// The timeline's wording.
abstract final class TimelineStrings {
  static const empty = 'No photos yet';
  static const emptyMessage = 'Add a folder on the Library tab to see your photos here.';
  static const loadFailed = 'Photos could not be loaded';
  static const retry = 'Try again';
  static const loading = 'Loading';
  static const scrubber = 'Drag to move through the timeline';

  static const _months = [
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
  static const _days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

  /// "October 2026".
  static String month(DateTime month) => '${_months[month.month - 1]} ${month.year}';

  /// "Sat, Oct 31", with the year when it is not [thisYear]'s.
  static String day(DateTime day, {required int thisYear}) {
    final text = '${_days[day.weekday - 1]}, ${_months[day.month - 1].substring(0, 3)} ${day.day}';
    return day.year == thisYear ? text : '$text, ${day.year}';
  }

  /// The scrubber's pill: "Oct 30", with the year when it is not [thisYear]'s.
  static String pill(DateTime day, {required int thisYear}) {
    final text = '${_months[day.month - 1].substring(0, 3)} ${day.day}';
    return day.year == thisYear ? text : '$text, ${day.year}';
  }

  /// What a screen reader says for a tile: "Video, Sat, Oct 31, 09:14".
  static String tile({required bool video, required DateTime at, required int thisYear}) {
    final time = '${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';
    return '${video ? 'Video' : 'Photo'}, ${day(at, thisYear: thisYear)}, $time';
  }

  /// A video's length on its tile: "0:42", "12:05", "1:02:03".
  static String duration(Duration d) {
    String two(int n) => n.toString().padLeft(2, '0');
    final h = d.inHours;
    final m = d.inMinutes % 60;
    final s = d.inSeconds % 60;
    return h > 0 ? '$h:${two(m)}:${two(s)}' : '$m:${two(s)}';
  }
}
