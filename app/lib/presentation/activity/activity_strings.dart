// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/activity.dart';
import '../../ui/format.dart';

/// Activity's wording.
abstract final class ActivityStrings {
  static const title = 'Activity';
  static const leftToDo = 'Left to do';
  static const now = 'Now';
  static const recently = 'Recently';
  static const nothingLeft = 'Nothing left to do.';
  static const pause = 'Pause';
  static const resume = 'Resume';

  static String details(int n) => '${formatCount(n)} details to read';
  static String previews(int n) => '${formatCount(n)} previews to download';
  static String today(int used, int limit) => 'Downloaded today: ${formatBytes(used)} of ${formatBytes(limit)}';
  static String slowed(Duration wait) => 'Drive asked us to slow down · retrying in ${wait.inSeconds} s';

  static String stage(WorkStage s) => switch (s) {
    WorkStage.listing => 'Listing folder',
    WorkStage.readingDetails => 'Reading details',
    WorkStage.downloadingPreview => 'Downloading preview',
    WorkStage.opening => 'Opening',
  };

  static String progress(WorkNow w) {
    final bytes = w.total == null ? formatBytes(w.bytes) : '${formatBytes(w.bytes)} of ${formatBytes(w.total!)}';
    return '$bytes · ${w.elapsed.inSeconds} s';
  }

  static String done(WorkDone d) => switch (d.result) {
    WorkResult.done => 'Done',
    WorkResult.failed => d.detail ?? 'Failed',
    WorkResult.stopped => d.detail ?? 'Stopped',
  };
}
