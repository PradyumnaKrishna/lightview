// SPDX-License-Identifier: GPL-3.0-or-later

/// What background work is doing, in the order the UI names it first.
enum SyncState { signedOut, paused, storageLow, checking, readingDetails, downloadingPreviews, waiting, upToDate }

/// Pushed by the engine at most once a second.
class LibraryStatus {
  const LibraryStatus({
    required this.state,
    this.detailsLeft = 0,
    this.previewsLeft = 0,
    this.thumbnailsLeft = 0,
    this.tilesWaiting = 0,
    this.lastCheck,
    this.nextCheck,
    this.usedTodayBytes = 0,
    this.waitingFor,
    this.needsOwner = 0,
    this.libraryGeneration = 0,
  });

  final SyncState state;
  final int detailsLeft;
  final int previewsLeft;

  final int thumbnailsLeft;

  /// Tiles with nothing to show until their preview downloads (videos, screenshots, stripped images).
  final int tilesWaiting;
  final DateTime? lastCheck;
  final DateTime? nextCheck;

  /// Downloaded today against the daily limit.
  final int usedTodayBytes;

  /// Why work waits, when [state] is [SyncState.waiting].
  final WaitReason? waitingFor;

  final int needsOwner;

  /// Moves whenever what the library shows may have changed: grids refetch on it.
  final int libraryGeneration;
}

enum WaitReason { charging, wifi, dailyLimit }
