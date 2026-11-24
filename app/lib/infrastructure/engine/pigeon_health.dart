// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/repair.dart';
import 'cause.dart';
import 'clients.dart';
import 'pigeon/health.g.dart' as pigeon;

/// Library health and repairs over contract v2: the only code that imports the health
/// Pigeon file.
class PigeonHealth implements HealthClient {
  /// [api] is the generated one; tests pass a fake.
  PigeonHealth([pigeon.HealthApi? api]) : _api = api ?? pigeon.HealthApi();

  final pigeon.HealthApi _api;

  @override
  Future<HealthReport> health() async {
    final m = await _api.report();
    return HealthReport(
      checks: [
        for (final c in m.checks)
          (
            kind: _kind(c.kind),
            label: '',
            severity: switch (c.severity) {
              pigeon.SeverityMessage.fine => Severity.fine,
              pigeon.SeverityMessage.handled => Severity.handled,
              pigeon.SeverityMessage.needsYou => Severity.needsYou,
              pigeon.SeverityMessage.cantFixHere => Severity.cantFixHere,
              pigeon.SeverityMessage.unknown => Severity.unknown,
            },
            ignored: c.ignored,
            facts: switch (c.facts) {
              pigeon.ListingFactsMessage(:final folders) => ListingFacts([
                for (final f in folders) (name: f.name, finishedAt: _time(f.finishedAt)),
              ]),
              pigeon.DetailsFactsMessage(:final oldestWaiting, :final budgetSpent) => DetailsFacts(
                oldestWaiting: _time(oldestWaiting),
                budgetSpent: budgetSpent,
              ),
              pigeon.LastRunFactsMessage(:final at) => LastRunFacts(_time(at)),
              pigeon.StandbyFactsMessage(:final bucket) => StandbyFacts(switch (bucket) {
                pigeon.StandbyBucketMessage.active => StandbyBucket.active,
                pigeon.StandbyBucketMessage.workingSet => StandbyBucket.workingSet,
                pigeon.StandbyBucketMessage.frequent => StandbyBucket.frequent,
                pigeon.StandbyBucketMessage.rare => StandbyBucket.rare,
                pigeon.StandbyBucketMessage.restricted => StandbyBucket.restricted,
                pigeon.StandbyBucketMessage.other => StandbyBucket.other,
              }),
              pigeon.StorageFactsMessage(:final freeBytes, :final floorBytes, :final paused) => StorageFacts(
                freeBytes: freeBytes,
                floorBytes: floorBytes,
                paused: paused,
              ),
              null => null,
            },
            action: switch (c.action) {
              pigeon.CheckActionMessage.allow => CheckAction.allow,
              pigeon.CheckActionMessage.openSettings => CheckAction.openSettings,
              pigeon.CheckActionMessage.indexNow => CheckAction.indexNow,
              pigeon.CheckActionMessage.readNow => CheckAction.readNow,
              null => null,
            },
          ),
      ],
      heldSweeps: [for (final h in m.heldSweeps) (folderId: h.folderId, name: h.name, missing: h.missing)],
      unlisted: [for (final u in m.unlisted) (folderId: u.folderId, path: u.path, cause: causeOf(u.cause))],
      groups: {for (final g in m.groups) _group(g.group): (files: g.files, hidden: g.hidden)},
      gone: (files: m.goneFiles, hidden: m.goneHidden),
    );
  }

  @override
  Future<({List<GoneFile> files, int hidden})> gone({int? folderId}) async {
    final m = await _api.gone(folderId);
    return (
      files: [
        for (final f in m.files)
          (
            id: f.id,
            name: f.name,
            folder: f.folder,
            bytes: f.bytes,
            since: DateTime.fromMillisecondsSinceEpoch(f.since),
          ),
      ],
      hidden: m.hidden,
    );
  }

  @override
  Future<GoneDeletion> deleteGone(Set<int> ids) async {
    final m = await _api.deleteGone(ids.toList());
    return (
      outcome: switch (m.outcome) {
        pigeon.DeleteGoneOutcomeMessage.deleted => GoneDeletionOutcome.deleted,
        pigeon.DeleteGoneOutcomeMessage.walkRunning => GoneDeletionOutcome.walkRunning,
        pigeon.DeleteGoneOutcomeMessage.sweepHeld => GoneDeletionOutcome.sweepHeld,
      },
      deleted: m.deleted,
    );
  }

  @override
  Future<List<ProblemFile>> problems(ProblemGroup group) async => [
    for (final p in await _api.problems(_groupMessage(group)))
      (
        id: p.id,
        name: p.name,
        folder: p.folder,
        bytes: p.bytes,
        kind: switch (p.kind) {
          pigeon.ProblemKindMessage.waiting => ProblemKind.waiting,
          pigeon.ProblemKindMessage.setAside => ProblemKind.setAside,
          pigeon.ProblemKindMessage.unreadable => ProblemKind.unreadable,
          pigeon.ProblemKindMessage.undecodable => ProblemKind.undecodable,
        },
        stage: switch (p.stage) {
          pigeon.ProblemStageMessage.details => ProblemStage.details,
          pigeon.ProblemStageMessage.preview => ProblemStage.preview,
          pigeon.ProblemStageMessage.analysis => ProblemStage.analysis,
        },
        failure: switch (p.failure) {
          pigeon.ProblemFailureMessage.notFound => ProblemFailure.notFound,
          pigeon.ProblemFailureMessage.changed => ProblemFailure.changed,
          pigeon.ProblemFailureMessage.readFailed => ProblemFailure.readFailed,
          pigeon.ProblemFailureMessage.interrupted => ProblemFailure.interrupted,
          pigeon.ProblemFailureMessage.other => ProblemFailure.other,
          null => null,
        },
        cause: causeOf(p.cause),
        detail: p.detail,
        attempts: p.attempts,
        maxAttempts: p.maxAttempts,
        lastTry: _time(p.lastTry),
        nextTry: _time(p.nextTry),
      ),
  ];

  @override
  Future<int> retryProblems(ProblemGroup group, {Set<String>? ids}) => _api.retry(_groupMessage(group), ids?.toList());

  @override
  Future<void> ignoreProblems(ProblemGroup group, {Set<String>? ids, bool ignored = true}) =>
      _api.ignore(_groupMessage(group), ids?.toList(), ignored);

  @override
  Future<Outcome<void>> fixCheck(CheckKind kind, {bool onMobileData = false}) async {
    final message = _kindMessage(kind);
    if (message == null) return const Done(null);
    return switch (await _api.fixCheck(message, onMobileData)) {
      null => const Done(null),
      final cause => Failed(causeOf(cause)),
    };
  }

  @override
  Future<void> ignoreCheck(CheckKind kind, {required bool ignored}) async {
    final message = _kindMessage(kind);
    if (message != null) await _api.ignoreCheck(message, ignored);
  }

  @override
  Future<List<RepairOffer>> repairs(RepairTarget target) async => [
    for (final o in await _api.repairs(_items(target)))
      RepairOffer(
        id: o.id,
        kind: switch (o.kind) {
          pigeon.RepairKindMessage.rederive => RepairKind.rederive,
          pigeon.RepairKindMessage.previewAgain => RepairKind.previewAgain,
          pigeon.RepairKindMessage.extraPreviews => RepairKind.extraPreviews,
          null => RepairKind.other,
        },
        label: o.label,
        files: o.files,
        recommended: o.recommended,
        downloadBytes: o.downloadBytes,
        freedBytes: o.freedBytes,
        comesBackBytes: o.comesBackBytes,
      ),
  ];

  @override
  Future<int> repair(RepairTarget target, Set<String> ids) => _api.repair(_items(target), ids.toList());

  static List<String>? _items(RepairTarget target) => switch (target) {
    ItemsTarget(:final ids) => ids.toList(),
    LibraryTarget() => null,
  };

  static DateTime? _time(int? ms) => ms == null ? null : DateTime.fromMillisecondsSinceEpoch(ms);

  static CheckKind _kind(pigeon.CheckKindMessage k) => switch (k) {
    pigeon.CheckKindMessage.listing => CheckKind.listing,
    pigeon.CheckKindMessage.details => CheckKind.details,
    pigeon.CheckKindMessage.lastRun => CheckKind.lastRun,
    pigeon.CheckKindMessage.batteryExempt => CheckKind.batteryExempt,
    pigeon.CheckKindMessage.standbyBucket => CheckKind.standbyBucket,
    pigeon.CheckKindMessage.powerSave => CheckKind.powerSave,
    pigeon.CheckKindMessage.backgroundRestricted => CheckKind.backgroundRestricted,
    pigeon.CheckKindMessage.samsungSleeping => CheckKind.samsungSleeping,
    pigeon.CheckKindMessage.storage => CheckKind.storage,
  };

  /// Null for [CheckKind.other]: a check from a newer engine, which this app can't name back.
  static pigeon.CheckKindMessage? _kindMessage(CheckKind k) => switch (k) {
    CheckKind.listing => pigeon.CheckKindMessage.listing,
    CheckKind.details => pigeon.CheckKindMessage.details,
    CheckKind.lastRun => pigeon.CheckKindMessage.lastRun,
    CheckKind.batteryExempt => pigeon.CheckKindMessage.batteryExempt,
    CheckKind.standbyBucket => pigeon.CheckKindMessage.standbyBucket,
    CheckKind.powerSave => pigeon.CheckKindMessage.powerSave,
    CheckKind.backgroundRestricted => pigeon.CheckKindMessage.backgroundRestricted,
    CheckKind.samsungSleeping => pigeon.CheckKindMessage.samsungSleeping,
    CheckKind.storage => pigeon.CheckKindMessage.storage,
    CheckKind.other => null,
  };

  static ProblemGroup _group(pigeon.ProblemGroupMessage g) => switch (g) {
    pigeon.ProblemGroupMessage.waiting => ProblemGroup.waiting,
    pigeon.ProblemGroupMessage.setAside => ProblemGroup.setAside,
    pigeon.ProblemGroupMessage.unreadable => ProblemGroup.unreadable,
    pigeon.ProblemGroupMessage.noPreview => ProblemGroup.noPreview,
    pigeon.ProblemGroupMessage.ignored => ProblemGroup.ignored,
  };

  static pigeon.ProblemGroupMessage _groupMessage(ProblemGroup g) => switch (g) {
    ProblemGroup.waiting => pigeon.ProblemGroupMessage.waiting,
    ProblemGroup.setAside => pigeon.ProblemGroupMessage.setAside,
    ProblemGroup.unreadable => pigeon.ProblemGroupMessage.unreadable,
    ProblemGroup.noPreview => pigeon.ProblemGroupMessage.noPreview,
    ProblemGroup.ignored => pigeon.ProblemGroupMessage.ignored,
  };
}
