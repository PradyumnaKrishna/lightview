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
  Future<SyncStatus> syncStatus() async => _status(await _api.status());

  @override
  Future<TurnOn> turnOn({String? passphrase}) async => switch (await _api.turnOn(passphrase)) {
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
  Future<List<SyncDevice>> devices() async => [
    for (final d in await _api.devices())
      (name: d.name, lastSynced: DateTime.fromMillisecondsSinceEpoch(d.lastSeen), thisDevice: d.thisDevice),
  ];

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
  );

  static SyncProblem _problem(pigeon.SyncProblemMessage p) => switch (p) {
    pigeon.SyncProblemMessage.signedOut => SyncProblem.signedOut,
    pigeon.SyncProblemMessage.offline => SyncProblem.offline,
    pigeon.SyncProblemMessage.noSpace => SyncProblem.noSpace,
    pigeon.SyncProblemMessage.keyChanged => SyncProblem.keyChanged,
    pigeon.SyncProblemMessage.damaged => SyncProblem.damaged,
    pigeon.SyncProblemMessage.unknown => SyncProblem.unknown,
  };
}
