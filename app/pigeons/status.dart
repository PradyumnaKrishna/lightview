// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: the library's state, pushed at most once a second.
// Regenerate: dart run pigeon --input pigeons/status.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/status.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/status/Status.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.status'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum SyncStateMessage {
  signedOut,
  paused,
  storageLow,
  checking,
  readingDetails,
  downloadingPreviews,
  waiting,
  upToDate,
}

enum WaitReasonMessage { charger, wifi, dailyLimit }

/// In the order they run.
enum StageMessage { keys, choices, walk, fetchDetails, fetchPreviews, details, local, previews, upload, copy, analysis }

/// [metered]: mobile data, a hotspot or metered Wi-Fi.
enum NetworkMessage { unmetered, metered, offline }

enum WaitMessage {
  paused,
  signedOut,
  storageLow,
  offline,
  wifi,
  charger,
  dailyLimit,
  needsPassphrase,
  batteryLow,
  systemJob,
  memory,
  hot,
}

/// [left] null when uncounted.
class StageStatusMessage {
  StageStatusMessage({required this.stage, this.left, this.waiting});
  StageMessage stage;
  int? left;
  WaitMessage? waiting;
}

class StatusMessage {
  StatusMessage({
    required this.state,
    required this.detailsLeft,
    required this.previewsLeft,
    required this.thumbnailsLeft,
    required this.tilesWaiting,
    required this.usedTodayBytes,
    required this.needsOwner,
    required this.libraryGeneration,
    required this.peopleGeneration,
    this.running,
    required this.stages,
    required this.network,
  });

  SyncStateMessage state;
  WaitReasonMessage? waitingFor;
  int detailsLeft;
  int previewsLeft;
  int thumbnailsLeft;
  int tilesWaiting;

  /// Epoch millis.
  int? lastCheck;
  int? nextCheck;
  int usedTodayBytes;
  int needsOwner;

  /// Bumped whenever what the library shows may have changed; pages refetch on it.
  int libraryGeneration;

  /// Bumped whenever People's faces, people or hidden photos may have changed.
  int peopleGeneration;

  /// The pipeline's stage running now, if any; what is left of it is in [stages].
  StageMessage? running;
  List<StageStatusMessage> stages;

  NetworkMessage network;
}

@EventChannelApi()
abstract class StatusEvents {
  StatusMessage status();
}
