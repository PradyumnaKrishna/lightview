// SPDX-License-Identifier: GPL-3.0-or-later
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
    pigeon.TurnOnFailedMessage(:final reason, :final problem) => TurnOnFailed(
      reason: reason,
      problem: _problem(problem),
    ),
  };

  @override
  Future<void> turnOff() => _api.turnOff();

  @override
  Future<SyncStatus> syncNow() async => _status(await _api.syncNow());

  @override
  Future<void> cancelSync() => _api.cancelSync();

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
  Future<SyncProblem?> removeDevice(String stream) async => switch (await _api.removeDevice(stream)) {
    final p? => _problem(p),
    null => null,
  };

  @override
  Future<bool?> driveDataExists() async => _driveData(await _api.driveData());

  @override
  Future<bool?> findDriveData() async => _driveData(await _api.findDriveData());

  @override
  Future<DeleteDriveData> deleteDriveData() async => switch (await _api.deleteDriveData()) {
    pigeon.DriveDataDeletedMessage(:final files) => DriveDataDeleted(files: files),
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
    unlocking: m.unlocking,
    needsKey: m.needsKey,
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
    pigeon.SyncProblemMessage.unknown => SyncProblem.unknown,
  };
}
