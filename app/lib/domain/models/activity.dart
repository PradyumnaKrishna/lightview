// SPDX-License-Identifier: GPL-3.0-or-later

enum WorkStage { listing, readingDetails, downloadingPreview, opening, analysing }

/// [total] is null while unknown.
typedef WorkNow = ({WorkStage stage, String? itemId, String name, int bytes, int? total, DateTime started});

enum WorkResult { done, failed, stopped }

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

typedef WorkDone = ({String name, WorkResult result, DateTime at, WorkWhy? why});

/// Pushed only while watched, at most four times a second.
typedef ActivitySnapshot = ({List<WorkNow> now, List<WorkDone> recent, DateTime? slowedUntil});
