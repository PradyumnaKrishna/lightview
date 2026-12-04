// SPDX-License-Identifier: GPL-3.0-or-later
/// Dates and tile labels shared by the timeline and the viewer.
library;

import '../../ui/format.dart';

const _days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/// "October 2026".
String monthTitle(DateTime month) => '${monthNames[month.month - 1]} ${month.year}';

/// "Sat, 31 Oct", or "Sat, 31 Oct 2025" when not in [thisYear]: day headers and the
/// scrubber's date pill.
String dayTitle(DateTime day, {required int thisYear}) =>
    '${_days[day.weekday - 1]}, ${formatDay(day, year: day.year != thisYear)}';

/// What a screen reader says for a tile: "Video, Sat, 31 Oct, 09:14".
String tileLabel({required bool video, required DateTime at, required int thisYear}) =>
    '${video ? 'Video' : 'Photo'}, ${dayTitle(at, thisYear: thisYear)}, ${formatTime(at)}';
