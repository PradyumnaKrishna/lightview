// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/selection_summary.dart';

/// The selection's wording.
abstract final class SelectionStrings {
  static const clear = 'Clear selection';

  /// "3 selected".
  static String count(int count) => '$count selected';
  static const share = 'Share';
  static const favorite = 'Favorite';
  static const addToAlbum = 'Add to album';
  static const archive = 'Archive';
  static const hide = 'Hide';
  static const save = 'Save';
  static const repair = 'Repair…';

  static const _months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

  /// "3 items · 2 photos, 1 video".
  static String counts(SelectionSummary s) {
    String plural(int n, String one) => '$n $one${n == 1 ? '' : 's'}';
    final kinds = [if (s.photos > 0) plural(s.photos, 'photo'), if (s.videos > 0) plural(s.videos, 'video')];
    return '${plural(s.count, 'item')} · ${kinds.join(', ')}';
  }

  /// "48.2 MB · 30 Oct – 31 Oct 2026".
  static String sizeAndDays(SelectionSummary s) => '${_size(s.bytes)} · ${_days(s.first, s.last)}';

  static String _size(int bytes) {
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    var value = bytes.toDouble();
    var unit = 0;
    while (value >= 1000 && unit < units.length - 1) {
      value /= 1000;
      unit++;
    }
    return '${unit == 0 ? value.toStringAsFixed(0) : value.toStringAsFixed(1)} ${units[unit]}';
  }

  static String _days(DateTime first, DateTime last) {
    String day(DateTime d, {bool year = true}) => '${d.day} ${_months[d.month - 1]}${year ? ' ${d.year}' : ''}';
    if (first == last) return day(first);
    return '${day(first, year: first.year != last.year)} – ${day(last)}';
  }
}
