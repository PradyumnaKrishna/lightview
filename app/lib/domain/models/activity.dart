// SPDX-License-Identifier: GPL-3.0-or-later

enum WorkStage { listing, readingDetails, downloadingPreview, opening }

/// [total] is null while unknown.
typedef WorkNow = ({WorkStage stage, String? itemId, String name, int bytes, int? total, DateTime started});

enum WorkResult { done, failed, stopped }

/// A piece of work that ended, newest first; [detail] says why it failed or stopped.
typedef WorkDone = ({String name, WorkResult result, DateTime at, String? detail});

/// Pushed only while watched, at most four times a second.
typedef ActivitySnapshot = ({List<WorkNow> now, List<WorkDone> recent, DateTime? slowedUntil});
