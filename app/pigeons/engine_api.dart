// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract between the Flutter UI and the Kotlin library engine.
// Regenerate after editing:  dart run pigeon --input pigeons/engine_api.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/engine/engine_api.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/EngineApi.g.kt',
    kotlinOptions: KotlinOptions(package: 'in.onpy.lightview'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// The latest scan of one folder.
class ScanMessage {
  ScanMessage({
    required this.status,
    required this.startedAtMillis,
    required this.finishedAtMillis,
    required this.seen,
    required this.added,
    required this.changed,
    required this.moved,
    required this.missing,
    required this.reappeared,
    required this.ignored,
    required this.error,
  });

  /// One of `running`, `complete`, `incomplete`, `failed`, `interrupted`.
  String status;
  int startedAtMillis;
  int? finishedAtMillis;
  int seen;
  int added;
  int changed;
  int moved;
  int missing;
  int reappeared;
  int ignored;
  String? error;
}

/// A library folder with its file counts.
class FolderMessage {
  FolderMessage({
    required this.id,
    required this.displayName,
    required this.presentFiles,
    required this.missingFiles,
    required this.lastScan,
  });

  int id;
  String displayName;
  int presentFiles;
  int missingFiles;
  ScanMessage? lastScan;
}

/// Everything the status screen shows.
class StatusMessage {
  StatusMessage({
    required this.folders,
    required this.indexing,
    required this.nextDailyRunAtMillis,
    required this.dailyBudgetBytes,
    required this.wifiOnly,
    required this.downloadedTodayBytes,
  });

  List<FolderMessage> folders;
  bool indexing;
  int? nextDailyRunAtMillis;
  int dailyBudgetBytes;
  bool wifiOnly;
  int downloadedTodayBytes;
}

/// Commands the UI sends to the engine.
@HostApi()
abstract class EngineHostApi {
  /// Opens the system folder picker; returns false if the user cancelled.
  @async
  bool addFolder();

  @async
  void removeFolder(int folderId);

  void indexNow();

  @async
  void setDailyBudget(int bytes);

  @async
  void setWifiOnly(bool wifiOnly);
}

/// Live status pushed from the engine.
@EventChannelApi()
abstract class EngineEvents {
  StatusMessage status();
}
