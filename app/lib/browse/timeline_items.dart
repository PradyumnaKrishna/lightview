// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';

import '../engine/engine_api.g.dart';
import 'timeline_layout.dart';

/// Items the viewer pages through, by position. Items load on demand, so an item
/// can be unknown for a moment; listeners hear when it arrives.
abstract interface class ViewerItems implements Listenable {
  int get length;

  /// The item at [index], or null until it has loaded. Asking starts the load.
  ItemMessage? operator [](int index);

  /// Where the item with [id] is now, if it is among the items loaded; null otherwise.
  int? indexOf(String id);
}

/// A fixed list, as a folder page shows it.
class ListViewerItems extends ChangeNotifier implements ViewerItems {
  ListViewerItems(this.items);

  final List<ItemMessage> items;

  @override
  int get length => items.length;

  @override
  ItemMessage? operator [](int index) => items[index];

  @override
  int? indexOf(String id) {
    final index = items.indexWhere((item) => item.id == id);
    return index < 0 ? null : index;
  }
}

/// Whole days, newest first, loaded together: [firstDay] up to but not including
/// [endDay] (positions in [TimelineItems.days]), holding items [firstItem] to [endItem].
typedef _Chunk = ({int firstDay, int endDay, int firstItem, int endItem});

/// The whole library by day of capture, newest first: day sizes up front, items once
/// something asks for them. The timeline and the viewer share one instance, so
/// swiping in the viewer crosses days.
///
/// Items load in chunks of whole days, about [_chunkSize] items each, so a busy month
/// never arrives as one large reply. Listeners hear when [days] changes and when
/// items arrive.
class TimelineItems extends ChangeNotifier implements ViewerItems {
  TimelineItems(this._api);

  final EngineHostApi _api;

  /// Null until the first load. Replaced only when day sizes change, so an
  /// unchanged instance means an unchanged layout.
  List<TimelineDay>? days;
  Object? error;

  /// Epoch day of each entry in [days].
  List<int> _epochDays = const [];

  /// Index of each day's first item, plus the total at the end.
  List<int> _starts = const [0];
  List<_Chunk> _chunks = const [];

  /// Loaded items by epoch day.
  final _items = <int, List<ItemMessage>>{};
  final _loading = <_Chunk>{};
  final _reloadAfterLoad = <_Chunk>{};
  bool _disposed = false;

  static const _chunkSize = 256;
  static const _dayMillis = Duration.millisecondsPerDay;

  @override
  int get length => _starts.last;

  @override
  ItemMessage? operator [](int index) {
    final chunk = _chunks[_chunkOf(index)];
    if (!_isLoaded(chunk)) unawaited(_load(chunk));
    return loadedAt(index);
  }

  /// The item at [index] if it has loaded, without starting a load; null past the end,
  /// as a row laid out for the previous day sizes may ask.
  ItemMessage? loadedAt(int index) {
    if (index >= length) return null;
    final day = _dayOf(index);
    final items = _items[_epochDays[day]];
    final offset = index - _starts[day];
    // A day can shrink between its count and its items; the rest stay unknown.
    return items != null && offset < items.length ? items[offset] : null;
  }

  @override
  int? indexOf(String id) {
    for (var day = 0; day < _epochDays.length; day++) {
      final offset = _items[_epochDays[day]]?.indexWhere((item) => item.id == id) ?? -1;
      // A day's items can outnumber its count between a reload and their refresh.
      if (offset >= 0 && offset < _starts[day + 1] - _starts[day]) return _starts[day] + offset;
    }
    return null;
  }

  /// Loads every chunk holding items from [first] up to but not including [end] that
  /// has not loaded yet.
  Future<void> loadRange(int first, int end) async {
    if (end <= first) return;
    await Future.wait([
      for (var i = _chunkOf(first); i < _chunks.length && _chunks[i].firstItem < end; i++)
        if (!_isLoaded(_chunks[i])) _load(_chunks[i]),
    ]);
  }

  /// Refreshes day sizes and any items already loaded, keeping current items until
  /// replacements arrive.
  Future<void> reload() async {
    try {
      final fresh = await _api.timelineDays(null);
      if (_disposed) return;
      error = null;
      if (!_sameDays(fresh)) _setDays(fresh);
      notifyListeners();
      for (final chunk in _chunks.where(_hasLoaded)) {
        unawaited(_load(chunk, force: true));
      }
    } catch (e) {
      if (_disposed) return;
      error = e;
      notifyListeners();
    }
  }

  bool _sameDays(List<DayMessage> fresh) {
    if (days == null || fresh.length != _epochDays.length) return false;
    for (final (i, day) in fresh.indexed) {
      if (day.epochDay != _epochDays[i] || day.count != days![i].count) return false;
    }
    return true;
  }

  void _setDays(List<DayMessage> fresh) {
    _epochDays = [for (final day in fresh) day.epochDay];
    days = [for (final day in fresh) (date: DateTime.utc(1970, 1, 1 + day.epochDay), count: day.count)];
    var total = 0;
    _starts = [0, for (final day in fresh) total += day.count];
    final present = _epochDays.toSet();
    _items.removeWhere((day, _) => !present.contains(day));
    final chunks = <_Chunk>[];
    var firstDay = 0;
    for (var day = 0; day < fresh.length; day++) {
      if (_starts[day + 1] - _starts[firstDay] >= _chunkSize || day == fresh.length - 1) {
        chunks.add((firstDay: firstDay, endDay: day + 1, firstItem: _starts[firstDay], endItem: _starts[day + 1]));
        firstDay = day + 1;
      }
    }
    _chunks = chunks;
  }

  bool _isLoaded(_Chunk chunk) {
    for (var day = chunk.firstDay; day < chunk.endDay; day++) {
      if (!_items.containsKey(_epochDays[day])) return false;
    }
    return true;
  }

  bool _hasLoaded(_Chunk chunk) {
    for (var day = chunk.firstDay; day < chunk.endDay; day++) {
      if (_items.containsKey(_epochDays[day])) return true;
    }
    return false;
  }

  /// Loads one chunk's items. A forced reload requested while that chunk is already
  /// loading runs again afterwards, so a catalog change is never missed.
  Future<void> _load(_Chunk chunk, {bool force = false}) async {
    if (_loading.contains(chunk)) {
      if (force) _reloadAfterLoad.add(chunk);
      return;
    }
    final epochDays = _epochDays;
    _loading.add(chunk);
    try {
      // Days are newest first: the chunk runs from its last day to the day after its first.
      final items = await _api.timelineItems(epochDays[chunk.endDay - 1], epochDays[chunk.firstDay] + 1, null);
      if (_disposed) return;
      // Days changed while loading; the reload that changed them loads afresh.
      if (!identical(epochDays, _epochDays)) return;
      final byDay = <int, List<ItemMessage>>{};
      for (final item in items) {
        final millis = item.localDateTimeMillis;
        (byDay[(millis - millis % _dayMillis) ~/ _dayMillis] ??= []).add(item);
      }
      for (var day = chunk.firstDay; day < chunk.endDay; day++) {
        _items[epochDays[day]] = byDay[epochDays[day]] ?? const [];
      }
      notifyListeners();
    } finally {
      _loading.remove(chunk);
    }
    if (_reloadAfterLoad.remove(chunk) && !_disposed) await _load(chunk, force: true);
  }

  int _dayOf(int index) => _lastStartingAtOrBefore(_epochDays.length, (i) => _starts[i], index);

  int _chunkOf(int index) => _lastStartingAtOrBefore(_chunks.length, (i) => _chunks[i].firstItem, index);

  /// The last of [length] runs, starting where [startOf] says in ascending order, that
  /// starts at or before [index].
  static int _lastStartingAtOrBefore(int length, int Function(int) startOf, int index) {
    var low = 0;
    var high = length - 1;
    while (low < high) {
      final middle = (low + high + 1) >> 1;
      if (startOf(middle) <= index) {
        low = middle;
      } else {
        high = middle - 1;
      }
    }
    return low;
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }
}
