// SPDX-License-Identifier: GPL-3.0-or-later

enum WorkStage { listing, readingDetails, downloadingPreview, opening }

/// A file or folder being worked on now; [total] is null while unknown.
typedef WorkNow = ({WorkStage stage, String name, int bytes, int? total, Duration elapsed});

enum WorkResult { done, failed, stopped }

/// A piece of work that ended, newest first; [detail] says why it failed or stopped.
typedef WorkDone = ({String name, WorkResult result, DateTime at, String? detail});

/// What background work is doing now, pushed while Activity is open (at most twice a
/// second). [slowedUntil] is set while Drive asked to slow down.
typedef ActivitySnapshot = ({List<WorkNow> now, List<WorkDone> recent, DateTime? slowedUntil});
