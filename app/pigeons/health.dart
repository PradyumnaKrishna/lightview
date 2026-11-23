// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: Library health and repairs. Regenerate: dart run pigeon --input pigeons/health.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/health.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/health/Health.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.health'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum CauseMessage { offline, signedOut, noPermission, noSpace, unreadable, unknown }

enum CheckKindMessage {
  listing,
  details,
  lastRun,
  batteryExempt,
  standbyBucket,
  powerSave,
  backgroundRestricted,
  samsungSleeping,
  storage,
}

enum SeverityMessage { fine, handled, needsYou, cantFixHere, unknown }

enum CheckActionMessage { allow, openSettings, indexNow, readNow }

class CheckMessage {
  CheckMessage({required this.kind, required this.severity, required this.ignored});
  CheckKindMessage kind;
  SeverityMessage severity;
  bool ignored;

  /// Null when its kind and severity say it all.
  CheckFactsMessage? facts;
  CheckActionMessage? action;
}

/// Times in epoch ms.
sealed class CheckFactsMessage {}

class ListingFactsMessage extends CheckFactsMessage {
  ListingFactsMessage({required this.folders});
  List<FolderListingMessage> folders;
}

/// [finishedAt] null when never listed completely.
class FolderListingMessage {
  FolderListingMessage({required this.name});
  String name;
  int? finishedAt;
}

/// [oldestWaiting] null when none waits; [budgetSpent] when today's data limit holds it.
class DetailsFactsMessage extends CheckFactsMessage {
  DetailsFactsMessage({required this.budgetSpent});
  int? oldestWaiting;
  bool budgetSpent;
}

/// [at] null when none has.
class LastRunFactsMessage extends CheckFactsMessage {
  int? at;
}

enum StandbyBucketMessage { active, workingSet, frequent, rare, restricted, other }

class StandbyFactsMessage extends CheckFactsMessage {
  StandbyFactsMessage({required this.bucket});
  StandbyBucketMessage bucket;
}

/// Background work pauses below [floorBytes].
class StorageFactsMessage extends CheckFactsMessage {
  StorageFactsMessage({required this.freeBytes, required this.floorBytes, required this.paused});
  int freeBytes;
  int floorBytes;
  bool paused;
}

class HeldSweepMessage {
  HeldSweepMessage({required this.folderId, required this.name, required this.missing});
  int folderId;
  String name;
  int missing;
}

class UnlistedMessage {
  UnlistedMessage({required this.folderId, required this.path, required this.cause});
  int folderId;
  String path;
  CauseMessage cause;
}

enum ProblemGroupMessage { waiting, setAside, unreadable, noPreview, ignored }

class GroupCountMessage {
  GroupCountMessage({required this.group, required this.files, required this.hidden});
  ProblemGroupMessage group;
  int files;
  int hidden;
}

class HealthReportMessage {
  HealthReportMessage({
    required this.checks,
    required this.heldSweeps,
    required this.unlisted,
    required this.groups,
    required this.goneFiles,
    required this.goneHidden,
  });
  List<CheckMessage> checks;
  List<HeldSweepMessage> heldSweeps;
  List<UnlistedMessage> unlisted;
  List<GroupCountMessage> groups;

  /// Hidden ones are counted apart, in [goneHidden].
  int goneFiles;
  int goneHidden;
}

/// [since] in epoch ms.
class GoneFileMessage {
  GoneFileMessage({
    required this.id,
    required this.name,
    required this.folder,
    required this.bytes,
    required this.since,
  });
  int id;
  String name;
  String folder;
  int bytes;
  int since;
}

/// [hidden] ones are counted, never listed.
class GoneMessage {
  GoneMessage({required this.files, required this.hidden});
  List<GoneFileMessage> files;
  int hidden;
}

enum DeleteGoneOutcomeMessage { deleted, walkRunning, sweepHeld }

class DeleteGoneMessage {
  DeleteGoneMessage({required this.outcome, required this.deleted});
  DeleteGoneOutcomeMessage outcome;
  int deleted;
}

enum ProblemKindMessage { waiting, setAside, unreadable, undecodable }

/// The work that failed: reading details, or making the preview.
enum ProblemStageMessage { details, preview }

enum ProblemFailureMessage { notFound, changed, readFailed, interrupted, other }

/// Times in epoch ms. [detail] is the technical message, for sharing; never worded for the user.
class ProblemMessage {
  ProblemMessage({
    required this.id,
    required this.name,
    required this.folder,
    required this.bytes,
    required this.kind,
    required this.stage,
    required this.cause,
    required this.attempts,
    required this.maxAttempts,
  });
  String id;
  String name;
  String folder;
  int bytes;
  ProblemKindMessage kind;
  ProblemStageMessage stage;
  ProblemFailureMessage? failure;
  CauseMessage cause;
  String? detail;
  int attempts;
  int maxAttempts;
  int? lastTry;
  int? nextTry;
}

enum RepairKindMessage { rederive, previewAgain, extraPreviews }

/// [id] stays the same across versions; [kind] is null for one this version doesn't name, shown by [label].
class RepairOfferMessage {
  RepairOfferMessage({
    required this.id,
    required this.label,
    required this.files,
    required this.recommended,
    required this.downloadBytes,
    required this.freedBytes,
    required this.comesBackBytes,
  });
  String id;
  RepairKindMessage? kind;
  String label;
  int files;
  bool recommended;
  int downloadBytes;
  int freedBytes;
  int comesBackBytes;
}

@HostApi()
abstract class HealthApi {
  @async
  HealthReportMessage report();

  @async
  List<ProblemMessage> problems(ProblemGroupMessage group);

  /// All folders when [folderId] is null.
  @async
  GoneMessage gone(int? folderId);

  /// Only from this phone, with kept data no present file uses: never Drive or the user's choices.
  @async
  DeleteGoneMessage deleteGone(List<int> ids);

  /// The whole group when [ids] is null. Returns how many were retried.
  @async
  int retry(ProblemGroupMessage group, List<String>? ids);

  /// The whole group when [ids] is null.
  @async
  void ignore(ProblemGroupMessage group, List<String>? ids, bool ignored);

  /// [onMobileData]: the user allowed mobile data for this run only (`SettingsApi.mobileConsentNeeded`).
  @async
  CauseMessage? fixCheck(CheckKindMessage kind, bool onMobileData);

  @async
  void ignoreCheck(CheckKindMessage kind, bool ignored);

  /// The whole library when [itemIds] is null.
  @async
  List<RepairOfferMessage> repairs(List<String>? itemIds);

  /// The whole library when [itemIds] is null. Returns the files touched.
  @async
  int repair(List<String>? itemIds, List<String> ids);
}
