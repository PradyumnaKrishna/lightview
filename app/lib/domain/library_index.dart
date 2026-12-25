// SPDX-License-Identifier: GPL-3.0-or-later
import 'models/library_day.dart';

/// [from] included, [until] excluded. One calendar month, so a new item never moves another month's chunk.
typedef DayChunk = ({DateTime from, DateTime until});

/// [days] as [newest] tells them now: whole days, newest first, holding at least [asked] items unless
/// the library has fewer.
List<LibraryDay> withNewestDays(List<LibraryDay> days, List<LibraryDay> newest, {required int asked}) {
  if (newest.fold(0, (items, d) => items + d.count) < asked) return newest;
  final oldest = newest.last.day;
  return [...newest, ...days.where((d) => d.day.isBefore(oldest))];
}

/// Numbered newest first, from the days' counts alone.
class LibraryIndex {
  LibraryIndex(this.days) : _starts = _startsOf(days) {
    final chunks = <DayChunk>[];
    final chunkOfDay = <int>[];
    for (var i = 0; i < days.length; i++) {
      final day = days[i].day;
      if (i == 0 || !sameMonth(days[i - 1].day, day)) {
        chunks.add((from: DateTime.utc(day.year, day.month), until: DateTime.utc(day.year, day.month + 1)));
      }
      chunkOfDay.add(chunks.length - 1);
    }
    this.chunks = List.unmodifiable(chunks);
    this.chunkOfDay = List.unmodifiable(chunkOfDay);
  }

  bool contains(int number) => number >= 0 && number < itemCount;

  /// Each count is positive.
  final List<LibraryDay> days;

  late final List<DayChunk> chunks;
  late final List<int> chunkOfDay;

  final List<int> _starts;

  int get itemCount => _starts.last;

  /// For `days.length`, the item count.
  int startOf(int day) => _starts[day];

  (int day, int index) locate(int number) {
    var low = 0;
    var high = days.length - 1;
    // The last day whose first item is at or before [number].
    while (low < high) {
      final mid = (low + high + 1) ~/ 2;
      if (_starts[mid] <= number) {
        low = mid;
      } else {
        high = mid - 1;
      }
    }
    return (low, number - _starts[low]);
  }

  DayChunk chunkOf(int number) => chunks[chunkOfDay[locate(number).$1]];

  static List<int> _startsOf(List<LibraryDay> days) {
    final starts = <int>[0];
    for (final d in days) {
      starts.add(starts.last + d.count);
    }
    return starts;
  }

  static bool sameMonth(DateTime a, DateTime b) => a.year == b.year && a.month == b.month;
}
