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
  String? detail;
  CheckActionMessage? action;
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
  HealthReportMessage({required this.checks, required this.heldSweeps, required this.unlisted, required this.groups});
  List<CheckMessage> checks;
  List<HeldSweepMessage> heldSweeps;
  List<UnlistedMessage> unlisted;
  List<GroupCountMessage> groups;
}

/// A problem file; times in epoch ms.
class ProblemMessage {
  ProblemMessage({
    required this.id,
    required this.name,
    required this.folder,
    required this.bytes,
    required this.cause,
    required this.attempts,
    required this.maxAttempts,
    required this.technical,
  });
  String id;
  String name;
  String folder;
  int bytes;
  CauseMessage cause;
  String? detail;
  int attempts;
  int maxAttempts;
  int? lastTry;
  int? nextTry;
  String technical;
}

enum RepairKindMessage { rederive, previewAgain, goneFiles, extraPreviews }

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

  /// The whole group when [ids] is null. Returns how many were retried.
  @async
  int retry(ProblemGroupMessage group, List<String>? ids);

  /// The whole group when [ids] is null.
  @async
  void ignore(ProblemGroupMessage group, List<String>? ids, bool ignored);

  /// Starts what fixing [kind] takes: a system screen, or work; why not, when it can't.
  @async
  CauseMessage? fixCheck(CheckKindMessage kind);

  @async
  void ignoreCheck(CheckKindMessage kind, bool ignored);

  /// Library health in words, to share.
  @async
  String reportText();

  /// The whole library when [itemIds] is null.
  @async
  List<RepairOfferMessage> repairs(List<String>? itemIds);

  /// The whole library when [itemIds] is null. Returns the files touched.
  @async
  int repair(List<String>? itemIds, List<String> ids);
}
