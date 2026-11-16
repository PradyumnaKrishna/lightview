// SPDX-License-Identifier: GPL-3.0-or-later

/// What a run did: the background pipeline, or (runs of builds before it) indexing, previews or sync.
enum RunWork { pipeline, indexing, previews, sync }

/// What started a run: a periodic request, the one that waits for the charger, the user's
/// run now, work asked for, a follow-up, a data transfer job, or another build's.
enum RunTrigger { periodic, charger, now, asked, followUp, job, other }

/// How a run ended; [paused] when the user paused background work, which is never a failure.
enum RunOutcome { finished, timeUp, offline, stopped, failed, paused, running }

/// One background run, as Settings › Background lists it; alike runs in a row are
/// collapsed into one with [times].
typedef BackgroundRun = ({
  RunWork work,
  RunTrigger trigger,
  RunOutcome outcome,
  DateTime started,
  Duration took,
  int times,
});
