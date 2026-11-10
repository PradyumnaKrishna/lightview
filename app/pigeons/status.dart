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
enum SyncStateMessage { signedOut, paused, storageLow, checking, readingDetails, downloadingPreviews, waiting, upToDate }

enum WaitReasonMessage { charger, wifi, dailyLimit }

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
    required this.choicesGeneration,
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
  int choicesGeneration;
}

@EventChannelApi()
abstract class StatusEvents {
  StatusMessage status();
}
