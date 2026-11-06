// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/selection_summary.dart';
import '../../ui/format.dart';

/// The selection's wording shared by several places, and text computed from values.
abstract final class SelectionStrings {
  /// "3 selected".
  static String count(int count) => '$count selected';

  /// "3 items · 2 photos, 1 video · 48.2 MB · 30 Oct – 31 Oct 2026".
  static String summary(SelectionSummary s) {
    String plural(int n, String one) => '$n $one${n == 1 ? '' : 's'}';
    final kinds = [if (s.photos > 0) plural(s.photos, 'photo'), if (s.videos > 0) plural(s.videos, 'video')];
    return [plural(s.count, 'item'), kinds.join(', '), formatBytes(s.bytes), formatDays(s.first, s.last)].join(' · ');
  }
}
