// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/services.dart';

import '../../domain/models/backup.dart';
import '../../domain/models/sync.dart';
import 'clients.dart';
import 'pigeon/sync.g.dart' as pigeon;

/// Keeping choices in step through Drive over contract v2: the only code that imports
/// the sync Pigeon file.
class PigeonSync implements SyncClient {
  PigeonSync([pigeon.SyncApi? api]) : _api = api ?? pigeon.SyncApi();

  final pigeon.SyncApi _api;

  @override
  Stream<SyncStatus> syncStatus() => pigeon.syncStatus().map(_status);

  /// The engine returns as soon as it has the ask; deriving the key runs in the background,
  /// and this waits for how it ended. Waiting for the phone (a pause, Wi-Fi) counts as on.
  @override
  Future<TurnOn> turnOn({String? passphrase}) async {
    final started = await _api.turnOn(passphrase);
    return _turnOn(started is pigeon.TurnOnStartedMessage ? await _api.turnOnOutcome() : started);
  }

  static TurnOn _turnOn(pigeon.TurnOnMessage m) => switch (m) {
    pigeon.TurnOnStartedMessage() || pigeon.TurnOnWaitingMessage() => const TurnedOn(created: false),
    pigeon.TurnedOnMessage(:final created) => TurnedOn(created: created),
    pigeon.TurnOnNeedsPassphraseMessage(:final libraryExists) => TurnOnNeedsPassphrase(libraryExists: libraryExists),
    pigeon.TurnOnWrongPassphraseMessage() => const TurnOnWrongPassphrase(),
    pigeon.TurnOnCancelledMessage() => const TurnOnCancelled(),
    pigeon.TurnOnRefusedMessage(:final refusal) => TurnOnRefused(switch (refusal) {
      pigeon.TurnOnRefusalMessage.newerApp => TurnOnRefusal.newerApp,
      pigeon.TurnOnRefusalMessage.damaged => TurnOnRefusal.damaged,
    }),
    pigeon.TurnOnFailedMessage(:final problem) => TurnOnFailed(_problem(problem)),
  };

  @override
  Future<void> turnOff() => _api.turnOff();

  @override
  Future<SyncStatus> syncNow() async => _status(await _api.syncNow());

  @override
  Future<void> cancelSync() => _api.cancelSync();

  @override
  Future<void> backUpNow() => _api.backUpNow();

  @override
  Future<Devices> devices() async => switch (await _api.devices()) {
    pigeon.DevicesListedMessage(:final devices) => DevicesListed([
      for (final d in devices)
        (
          stream: d.stream,
          name: d.name,
          lastSynced: DateTime.fromMillisecondsSinceEpoch(d.lastSeen),
          thisDevice: d.thisDevice,
          stale: d.stale,
        ),
    ]),
    pigeon.DevicesNeedKeyMessage() => const DevicesNeedKey(),
  };

  @override
  Future<RemoveDevice> removeDevice(String stream) async => switch (await _api.removeDevice(stream)) {
    pigeon.DeviceRemovedMessage(:final newKey?) => DeviceRemovedNewKey(newKey),
    pigeon.DeviceRemovedMessage() => const DeviceRemoved(),
    pigeon.RemoveDeviceFailedMessage(:final problem) => RemoveDeviceFailed(_problem(problem)),
  };

  @override
  Future<List<SyncCopy>> copies() async => [
    for (final c in await _api.copies())
      (
        id: c.id,
        at: DateTime.fromMillisecondsSinceEpoch(c.at),
        device: c.device,
        level: switch (c.level) {
          pigeon.CopyLevelMessage.data => BackupLevel.data,
          pigeon.CopyLevelMessage.details => BackupLevel.details,
          pigeon.CopyLevelMessage.complete => BackupLevel.complete,
        },
        bytes: c.bytes,
        thisDevice: c.thisDevice,
      ),
  ];

  @override
  Future<SyncProblem?> restoreCopy(String id) async => _maybe(await _api.restoreCopy(id));

  @override
  Future<SyncProblem?> revertChoices(String id) async => _maybe(await _api.revertChoices(id));

  @override
  Future<void> cancelIntent(int id) => _api.cancelIntent(id);

  static SyncProblem? _maybe(pigeon.SyncProblemMessage? p) => p == null ? null : _problem(p);

  @override
  Future<DriveSpace?> driveSpace() async => switch (await _api.driveSpace()) {
    null => null,
    final s => (
      total: s.total,
      choices: s.choices,
      details: s.details,
      previews: s.previews,
      copies: s.copies,
      free: s.free,
    ),
  };

  @override
  Future<bool?> driveDataExists() async => _driveData(await _api.driveData());

  /// A call that fails across the bridge reads as Drive unreachable: the first run goes on.
  @override
  Future<bool?> findDriveData() async {
    try {
      return _driveData(await _api.findDriveData());
    } on PlatformException {
      return null;
    }
  }

  @override
  Future<DeleteDriveData> deleteDriveData() async => switch (await _api.deleteDriveData()) {
    pigeon.DeleteDriveDataStartedMessage() => const DeleteDriveDataStarted(),
    pigeon.DeleteDriveDataRefusedMessage(:final device) => DeleteDriveDataRefused(device),
    pigeon.DeleteDriveDataCancelledMessage() => const DeleteDriveDataCancelled(),
    pigeon.DeleteDriveDataFailedMessage(:final problem) => DeleteDriveDataFailed(_problem(problem)),
  };

  static SyncStatus _status(pigeon.SyncStatusMessage m) => SyncStatus(
    on: m.on,
    lastSynced: switch (m.lastSynced) {
      final ms? => DateTime.fromMillisecondsSinceEpoch(ms),
      null => null,
    },
    problem: switch (m.problem) {
      final p? => _problem(p),
      null => null,
    },
    problemDevice: m.problemDevice,
    problemAt: switch (m.problemAt) {
      final ms? => DateTime.fromMillisecondsSinceEpoch(ms),
      null => null,
    },
    unlocking: m.unlocking,
    needsKey: m.needsKey,
    keyReplaced: m.keyReplaced,
    intents: [
      for (final i in m.intents)
        (
          id: i.id,
          kind: switch (i.kind) {
            pigeon.SyncIntentKindMessage.turnOn => SyncIntentKind.turnOn,
            pigeon.SyncIntentKindMessage.remove => SyncIntentKind.remove,
            pigeon.SyncIntentKindMessage.changeKey => SyncIntentKind.changeKey,
            pigeon.SyncIntentKindMessage.restore => SyncIntentKind.restore,
            pigeon.SyncIntentKindMessage.revert => SyncIntentKind.revert,
            pigeon.SyncIntentKindMessage.deleteAll => SyncIntentKind.deleteAll,
          },
          target: i.target,
          problem: switch (i.problem) {
            final p? => _problem(p),
            null => null,
          },
          failed: i.failed,
        ),
    ],
  );

  static bool? _driveData(pigeon.DriveDataMessage m) => switch (m) {
    pigeon.DriveDataMessage.exists => true,
    pigeon.DriveDataMessage.none => false,
    pigeon.DriveDataMessage.unknown => null,
  };

  static SyncProblem _problem(pigeon.SyncProblemMessage p) => switch (p) {
    pigeon.SyncProblemMessage.signedOut => SyncProblem.signedOut,
    pigeon.SyncProblemMessage.offline => SyncProblem.offline,
    pigeon.SyncProblemMessage.noSpace => SyncProblem.noSpace,
    pigeon.SyncProblemMessage.keyChanged => SyncProblem.keyChanged,
    pigeon.SyncProblemMessage.passphraseChanged => SyncProblem.passphraseChanged,
    pigeon.SyncProblemMessage.damaged => SyncProblem.damaged,
    pigeon.SyncProblemMessage.rollback => SyncProblem.rollback,
    pigeon.SyncProblemMessage.needsUpdate => SyncProblem.needsUpdate,
    pigeon.SyncProblemMessage.libraryDeleted => SyncProblem.libraryDeleted,
    pigeon.SyncProblemMessage.libraryGone => SyncProblem.libraryGone,
    pigeon.SyncProblemMessage.unknown => SyncProblem.unknown,
  };
}
