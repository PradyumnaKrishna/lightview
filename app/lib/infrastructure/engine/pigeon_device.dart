// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/activity.dart';
import '../../domain/models/background_run.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import 'cause.dart';
import 'clients.dart';
import 'pigeon/device.g.dart' as pigeon;

/// The phone and the app's own state over contract v2: the only code that imports the
/// device Pigeon file.
class PigeonDevice implements DeviceClient {
  /// [api] is the generated one; tests pass a fake.
  PigeonDevice([pigeon.DeviceApi? api]) : _api = api ?? pigeon.DeviceApi();

  final pigeon.DeviceApi _api;

  @override
  Stream<Destination> navigation() => pigeon.navigation().map(
    (m) => switch (m) {
      pigeon.DestinationMessage.activity => Destination.activity,
      pigeon.DestinationMessage.health => Destination.health,
      pigeon.DestinationMessage.backup => Destination.backup,
    },
  );

  @override
  Future<AuthOutcome> authenticate(String reason) async => switch (await _api.authenticate(reason)) {
    pigeon.AuthMessage.passed => AuthOutcome.passed,
    pigeon.AuthMessage.failed => AuthOutcome.failed,
    pigeon.AuthMessage.unavailable => AuthOutcome.unavailable,
  };

  @override
  Future<void> setSecureScreen({required bool on}) => _api.setSecureScreen(on);

  @override
  Future<void> copySecret(String text) => _api.copySecret(text);

  @override
  Future<String> appVersion() => _api.appVersion();

  @override
  Future<String> diagnostics() => _api.diagnostics();

  @override
  Future<void> shareText(String text) => _api.shareText(text);

  @override
  Future<StorageUse> storage() async {
    final m = await _api.storage();
    return {
      StoragePart.previews: m.previews,
      StoragePart.thumbnails: m.thumbnails,
      StoragePart.details: m.details,
      StoragePart.catalog: m.catalog,
      StoragePart.originalCache: m.originalCache,
      StoragePart.other: m.other,
    };
  }

  @override
  Future<int> clearOriginalCache() => _api.clearOriginalCache();

  @override
  Future<List<PreviewEstimate>> previewEstimates() async {
    return [
      for (final e in await _api.previewEstimates())
        (
          scope: switch (e.scope) {
            pigeon.PreviewScopeMessage.all => PreviewScope.all,
            pigeon.PreviewScopeMessage.lastYear => PreviewScope.lastYear,
            pigeon.PreviewScopeMessage.openedOnly => PreviewScope.openedOnly,
          },
          toDownload: e.items,
          downloadBytes: e.downloadBytes,
          days: e.days,
          onPhoneBytes: e.storageBytes,
        ),
    ];
  }

  @override
  Future<Outcome<void>> downloadPreviewsNow() async => switch (await _api.downloadPreviewsNow()) {
    null => const Done(null),
    final cause => Failed(causeOf(cause)),
  };

  @override
  Future<List<BackgroundRun>> runs() async => [
    for (final r in await _api.runs())
      (
        work: switch (r.work) {
          pigeon.RunWorkMessage.indexing => RunWork.indexing,
          pigeon.RunWorkMessage.previews => RunWork.previews,
          pigeon.RunWorkMessage.sync => RunWork.sync,
          pigeon.RunWorkMessage.pipeline => RunWork.pipeline,
        },
        trigger: switch (r.trigger) {
          pigeon.RunTriggerMessage.periodic => RunTrigger.periodic,
          pigeon.RunTriggerMessage.charger => RunTrigger.charger,
          pigeon.RunTriggerMessage.now => RunTrigger.now,
          pigeon.RunTriggerMessage.asked => RunTrigger.asked,
          pigeon.RunTriggerMessage.followUp => RunTrigger.followUp,
          pigeon.RunTriggerMessage.job => RunTrigger.job,
          pigeon.RunTriggerMessage.other => RunTrigger.other,
        },
        outcome: switch (r.outcome) {
          pigeon.RunOutcomeMessage.finished => RunOutcome.finished,
          pigeon.RunOutcomeMessage.timeUp => RunOutcome.timeUp,
          pigeon.RunOutcomeMessage.offline => RunOutcome.offline,
          pigeon.RunOutcomeMessage.stopped => RunOutcome.stopped,
          pigeon.RunOutcomeMessage.failed => RunOutcome.failed,
          pigeon.RunOutcomeMessage.running => RunOutcome.running,
          pigeon.RunOutcomeMessage.paused => RunOutcome.paused,
        },
        started: DateTime.fromMillisecondsSinceEpoch(r.started),
        took: Duration(milliseconds: r.tookMs),
        times: r.times,
      ),
  ];

  /// Pushed by the engine as work starts, reads and finishes; one listener at a time.
  @override
  Stream<ActivitySnapshot> activity() => pigeon.activity().map(
    (m) => (
      now: [
        for (final w in m.now)
          (
            stage: switch (w.stage) {
              pigeon.WorkStageMessage.listing => WorkStage.listing,
              pigeon.WorkStageMessage.readingDetails => WorkStage.readingDetails,
              pigeon.WorkStageMessage.downloadingPreview => WorkStage.downloadingPreview,
              pigeon.WorkStageMessage.opening => WorkStage.opening,
            },
            itemId: w.itemId,
            name: w.name,
            bytes: w.bytes,
            total: w.total,
            started: DateTime.fromMillisecondsSinceEpoch(w.startedMs),
          ),
      ],
      recent: [
        for (final d in m.recent)
          (
            name: d.name,
            result: switch (d.result) {
              pigeon.WorkResultMessage.done => WorkResult.done,
              pigeon.WorkResultMessage.failed => WorkResult.failed,
              pigeon.WorkResultMessage.stopped => WorkResult.stopped,
            },
            at: DateTime.fromMillisecondsSinceEpoch(d.at),
            why: switch (d.why) {
              pigeon.WorkWhyMessage.offline => WorkWhy.offline,
              pigeon.WorkWhyMessage.signedOut => WorkWhy.signedOut,
              pigeon.WorkWhyMessage.noPermission => WorkWhy.noPermission,
              pigeon.WorkWhyMessage.noSpace => WorkWhy.noSpace,
              pigeon.WorkWhyMessage.unreadable => WorkWhy.unreadable,
              pigeon.WorkWhyMessage.unknown => WorkWhy.unknown,
              pigeon.WorkWhyMessage.dailyLimit => WorkWhy.dailyLimit,
              pigeon.WorkWhyMessage.detailsUnreadable => WorkWhy.detailsUnreadable,
              pigeon.WorkWhyMessage.undecodable => WorkWhy.undecodable,
              null => null,
            },
          ),
      ],
      slowedUntil: null,
    ),
  );
}
