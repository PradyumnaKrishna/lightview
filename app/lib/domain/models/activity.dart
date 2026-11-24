// SPDX-License-Identifier: GPL-3.0-or-later

enum WorkStage { listing, readingDetails, downloadingPreview, opening, analysing }

/// [total] is null while unknown.
typedef WorkNow = ({WorkStage stage, String? itemId, String name, int bytes, int? total, DateTime started});

enum WorkResult { done, failed, stopped }

/// Why work failed or stopped: the source's causes (as [Cause]'s), today's data limit,
/// details that couldn't be read from the file, or a file this phone can't decode.
enum WorkWhy {
  offline,
  signedOut,
  noPermission,
  noSpace,
  unreadable,
  unknown,
  dailyLimit,
  detailsUnreadable,
  undecodable,
}

/// A piece of work that ended, newest first; [why] it failed or stopped, when known.
typedef WorkDone = ({String name, WorkResult result, DateTime at, WorkWhy? why});

/// Pushed only while watched, at most four times a second.
typedef ActivitySnapshot = ({List<WorkNow> now, List<WorkDone> recent, DateTime? slowedUntil});
