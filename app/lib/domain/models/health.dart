// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

/// A check this app version doesn't know arrives as [other], with the engine's label.
enum CheckKind {
  listing,
  details,
  lastRun,
  batteryExempt,
  standbyBucket,
  powerSave,
  backgroundRestricted,
  samsungSleeping,
  storage,
  other,
}

enum Severity { fine, handled, needsYou, cantFixHere, unknown }

enum CheckAction { allow, openSettings, indexNow, readNow }

/// [facts] is null when kind and severity say it all.
typedef HealthCheck = ({
  CheckKind kind,
  String label,
  Severity severity,
  bool ignored,
  CheckFacts? facts,
  CheckAction? action,
});

sealed class CheckFacts {
  const CheckFacts();
}

final class ListingFacts extends CheckFacts {
  const ListingFacts(this.folders, {this.paused = false});
  final List<({String name, DateTime? finishedAt})> folders;

  /// Late only because background activity is paused.
  final bool paused;
}

final class DetailsFacts extends CheckFacts {
  const DetailsFacts({this.oldestWaiting, this.budgetSpent = false, this.paused = false});
  final DateTime? oldestWaiting;
  final bool budgetSpent;

  /// Waiting only because background activity is paused.
  final bool paused;
}

final class LastRunFacts extends CheckFacts {
  const LastRunFacts(this.at);
  final DateTime? at;
}

enum StandbyBucket { active, workingSet, frequent, rare, restricted, other }

final class StandbyFacts extends CheckFacts {
  const StandbyFacts(this.bucket);
  final StandbyBucket bucket;
}

/// [paused] can be true above the floor (a write that failed).
final class StorageFacts extends CheckFacts {
  const StorageFacts({required this.freeBytes, required this.floorBytes, this.paused = false});
  final int freeBytes;
  final int floorBytes;
  final bool paused;
}

/// In the order Library health shows them.
enum ProblemGroup { waiting, setAside, unreadable, noPreview, ignored }

class HealthReport {
  const HealthReport({
    required this.checks,
    required this.heldSweeps,
    required this.unlisted,
    required this.groups,
    this.gone = (files: 0, hidden: 0),
  });

  final List<HealthCheck> checks;

  /// Held until the user decides whether to hide the missing files.
  final List<({int folderId, String name, int missing})> heldSweeps;

  final List<({int folderId, String path, Cause cause})> unlisted;

  /// Files per group, hidden ones counted apart so they are never named.
  final Map<ProblemGroup, ({int files, int hidden})> groups;

  final ({int files, int hidden}) gone;
}

/// Back as it was if a walk finds it again.
typedef GoneFile = ({int id, String name, String folder, int bytes, DateTime since});

/// Gone files are deleted only while no walk runs and no sweep waits for the user.
enum GoneDeletionOutcome { deleted, walkRunning, sweepHeld }

typedef GoneDeletion = ({GoneDeletionOutcome outcome, int deleted});

enum ProblemKind { waiting, setAside, unreadable, undecodable }

enum ProblemStage { details, preview, analysis }

enum ProblemFailure { notFound, changed, readFailed, interrupted, other }

/// [failure] only for a retried file; [detail] is the engine's technical error, only for sharing.
typedef ProblemFile = ({
  String id,
  String name,
  String folder,
  int bytes,
  ProblemKind kind,
  ProblemStage stage,
  ProblemFailure? failure,
  Cause cause,
  String? detail,
  int attempts,
  int maxAttempts,
  DateTime? lastTry,
  DateTime? nextTry,
});
