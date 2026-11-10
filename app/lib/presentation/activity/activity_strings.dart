// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/activity.dart';
import '../../ui/format.dart';

/// Activity's wording shared by several places, and text computed from values.
abstract final class ActivityStrings {
  static String details(int n) => '${formatCount(n)} details to read';
  static String previews(int n) => '${formatCount(n)} previews to download';
  static String thumbnails(int n) => '${formatCount(n)} thumbnails to make';
  static String tilesWaiting(int n, {required bool onlyOpened}) =>
      '${formatCount(n)} ${n == 1 ? 'tile is' : 'tiles are'} waiting for a preview${onlyOpened ? ', made when opened' : ''}';
  static String today(int used, int limit) => 'Downloaded today: ${formatBytes(used)} of ${formatBytes(limit)}';
  static String slowed(Duration wait) => 'Drive asked us to slow down · retrying in ${wait.inSeconds} s';

  static String stage(WorkStage s) => switch (s) {
    WorkStage.listing => 'Listing folder',
    WorkStage.readingDetails => 'Reading details',
    WorkStage.downloadingPreview => 'Downloading preview',
    WorkStage.opening => 'Opening',
  };

  /// "1.2 MB of 4.6 MB · 7 s": bytes read, and the time since [w] started until [now].
  static String progress(WorkNow w, DateTime now) {
    final bytes = w.total == null ? formatBytes(w.bytes) : '${formatBytes(w.bytes)} of ${formatBytes(w.total!)}';
    return '$bytes · ${now.difference(w.started).inSeconds} s';
  }

  static String done(WorkDone d) => switch (d.result) {
    WorkResult.done => 'Done',
    WorkResult.failed => d.detail ?? 'Failed',
    WorkResult.stopped => d.detail ?? 'Stopped',
  };
}
