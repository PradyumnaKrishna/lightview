// SPDX-License-Identifier: GPL-3.0-or-later

/// What a run did: the background pipeline, or (runs of builds before it) indexing, previews or sync.
enum RunWork { pipeline, indexing, previews, sync }

/// How a run ended; [paused] when the user paused background work, which is never a failure.
enum RunOutcome { finished, timeUp, offline, stopped, failed, paused, running }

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
