// SPDX-License-Identifier: GPL-3.0-or-later

enum RunWork { indexing, previews, sync }

enum RunOutcome { finished, timeUp, offline, stopped, failed, running }

/// One background run, as Settings › Background lists it; alike runs in a row are
/// collapsed into one with [times].
typedef BackgroundRun = ({
  RunWork work,
  String trigger,
  RunOutcome outcome,
  DateTime started,
  Duration took,
  int times,
});
