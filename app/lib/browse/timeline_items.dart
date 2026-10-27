// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';

import '../engine/engine_api.g.dart';

/// Items the viewer pages through, by position. Months load on demand, so an item
/// can be unknown for a moment; listeners hear when it arrives.
abstract interface class ViewerItems implements Listenable {
  int get length;

  /// The item at [index], or null until it has loaded. Asking starts the load.
  ItemMessage? operator [](int index);
}

/// A fixed list, as a folder page shows it.
class ListViewerItems extends ChangeNotifier implements ViewerItems {
  ListViewerItems(this.items);

  final List<ItemMessage> items;

  @override
  int get length => items.length;

  @override
  ItemMessage? operator [](int index) => items[index];
}

/// The whole library by month of capture, newest first: month sizes up front, each
/// month's items once something asks for them. The timeline and the viewer share
/// one instance, so swiping in the viewer crosses months.
class TimelineItems extends ChangeNotifier implements ViewerItems {
  TimelineItems(this._api);

  final EngineHostApi _api;

  /// Null until the first load.
  List<MonthMessage>? months;
  Object? error;

  /// Index of each month's first item, plus the total at the end.
  List<int> _starts = const [0];
  final _items = <String, List<ItemMessage>>{};
  final _loading = <String>{};
  final _reloadAfterLoad = <String>{};
  bool _disposed = false;

  static String _key(MonthMessage m) => '${m.year}-${m.month}';

  @override
  int get length => _starts.last;

  /// The month's items, or null until loaded.
  List<ItemMessage>? itemsOf(MonthMessage month) => _items[_key(month)];

  @override
  ItemMessage? operator [](int index) {
    final month = months![_monthOf(index)];
    if (!_items.containsKey(_key(month))) unawaited(load(month));
    return loadedAt(index);
  }

  /// The item at [index] if its month has loaded, without starting a load.
  ItemMessage? loadedAt(int index) {
    final month = _monthOf(index);
    final items = _items[_key(months![month])];
    final offset = index - _starts[month];
    // A month can shrink between its count and its items; the rest stay unknown.
    return items != null && offset < items.length ? items[offset] : null;
  }

  int _monthOf(int index) {
    var low = 0;
    var high = months!.length - 1;
    while (low < high) {
      final middle = (low + high + 1) >> 1;
      if (_starts[middle] <= index) {
        low = middle;
      } else {
        high = middle - 1;
      }
    }
    return low;
  }

  /// Refreshes month sizes and any months already loaded, keeping current items
  /// until replacements arrive.
  Future<void> reload() async {
    try {
      final fresh = await _api.timelineMonths(null);
      if (_disposed) return;
      final keys = fresh.map(_key).toSet();
      months = fresh;
      error = null;
      var total = 0;
      _starts = [for (final month in fresh) total += month.count]..insert(0, 0);
      _items.removeWhere((key, _) => !keys.contains(key));
      notifyListeners();
      for (final month in fresh.where((m) => _items.containsKey(_key(m)))) {
        unawaited(load(month, force: true));
      }
    } catch (e) {
      if (_disposed) return;
      error = e;
      notifyListeners();
    }
  }

  /// Loads one month's items. A forced reload requested while that month is
  /// already loading runs again afterwards, so a catalog change is never missed.
  Future<void> load(MonthMessage month, {bool force = false}) async {
    final key = _key(month);
    if (_loading.contains(key)) {
      if (force) _reloadAfterLoad.add(key);
      return;
    }
    if (!force && _items.containsKey(key)) return;
    _loading.add(key);
    try {
      final items = await _api.timelineMonth(month.year, month.month, null);
      if (_disposed) return;
      _items[key] = items;
      notifyListeners();
    } finally {
      _loading.remove(key);
    }
    if (_reloadAfterLoad.remove(key) && !_disposed) await load(month, force: true);
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }
}
