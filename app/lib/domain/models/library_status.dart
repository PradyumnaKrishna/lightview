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
    this.peopleGeneration = 0,
    this.running,
    this.stages = const [],
    this.network = NetworkClass.unmetered,
  });

  final SyncState state;
  final int detailsLeft;
  final int previewsLeft;

  final int thumbnailsLeft;

  /// Tiles with nothing to show until their preview downloads (videos, screenshots, stripped images).
  final int tilesWaiting;
  final DateTime? lastCheck;
  final DateTime? nextCheck;

  final int usedTodayBytes;

  /// Why work waits, when [state] is [SyncState.waiting].
  final WaitReason? waitingFor;

  final int needsOwner;

  /// Moves whenever what the library shows may have changed: grids refetch on it.
  final int libraryGeneration;

  /// Moves whenever People's faces, people or hidden photos may have changed: the viewer's faces follow it.
  final int peopleGeneration;

  /// The background stage running now, null between runs; what is left of it is in [stages].
  final Stage? running;

  /// As counted when its slice began; null when nothing runs or its work isn't counted.
  int? get runningLeft => stages.where((s) => s.stage == running).firstOrNull?.left;

  /// In the order they run.
  final List<StageStatus> stages;

  /// The network the phone is on now.
  final NetworkClass network;
}

enum WaitReason { charging, wifi, dailyLimit }

enum NetworkClass { unmetered, metered, offline }

/// The stages of background work, in the order they run.
enum Stage {
  keys,
  choices,
  walk,
  fetchDetails,
  fetchPreviews,
  details,
  local,
  previews,
  upload,
  copy,

  /// Smart features analysing kept previews, after every other stage.
  analysis;

  bool get isSync =>
      this == keys ||
      this == choices ||
      this == fetchDetails ||
      this == fetchPreviews ||
      this == upload ||
      this == copy;
}

/// [systemJob]: only analysis waits for it, until the system starts analysis's own job.
/// [memory] and [hot]: only analysis stops for them, for a minute.
enum StageWait {
  paused,
  signedOut,
  storageLow,
  batteryLow,
  offline,
  wifi,
  charger,
  dailyLimit,
  needsPassphrase,
  systemJob,
  memory,
  hot,
}

/// [left] is null when uncounted.
typedef StageStatus = ({Stage stage, int? left, StageWait? waiting});
