// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/selection_summary.dart';
import '../../ui/format.dart';

/// The selection's wording.
abstract final class SelectionStrings {
  static const clear = 'Clear selection';

  /// "3 selected".
  static String count(int count) => '$count selected';
  static const share = 'Share';
  static const favorite = 'Favorite';
  static const unfavorite = 'Unfavorite';
  static const addToAlbum = 'Add to album';
  static const archive = 'Archive';
  static const hide = 'Hide';
  static const unhide = 'Unhide';
  static const unarchive = 'Unarchive';
  static const removeFromAlbum = 'Remove from album';
  static const save = 'Save';
  static const repair = 'Repair…';

  /// "3 items · 2 photos, 1 video".
  static String counts(SelectionSummary s) {
    String plural(int n, String one) => '$n $one${n == 1 ? '' : 's'}';
    final kinds = [if (s.photos > 0) plural(s.photos, 'photo'), if (s.videos > 0) plural(s.videos, 'video')];
    return '${plural(s.count, 'item')} · ${kinds.join(', ')}';
  }

  /// "48.2 MB · 30 Oct – 31 Oct 2026".
  static String sizeAndDays(SelectionSummary s) => '${formatBytes(s.bytes)} · ${formatDays(s.first, s.last)}';
}
