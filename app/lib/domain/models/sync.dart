// SPDX-License-Identifier: GPL-3.0-or-later

/// Why the last sync of the user's choices didn't finish cleanly.
enum SyncProblem {
  signedOut,

  offline,

  noSpace,

  /// Another device changed the passphrase or the library's key; this phone must join again.
  keyChanged,

  damaged,

  unknown,
}

/// Whether this phone keeps its choices in step through Drive ([on]), when it last
/// finished a sync ([lastSynced], null before the first), and why the last one didn't
/// finish cleanly ([problem], null when it did).
final class SyncStatus {
  const SyncStatus({required this.on, this.lastSynced, this.problem});

  static const off = SyncStatus(on: false);

  final bool on;
  final DateTime? lastSynced;
  final SyncProblem? problem;
}

sealed class TurnOn {
  const TurnOn();
}

final class TurnedOn extends TurnOn {
  const TurnedOn({required this.created});
  final bool created;
}

final class TurnOnNeedsPassphrase extends TurnOn {
  const TurnOnNeedsPassphrase({required this.libraryExists});
  final bool libraryExists;
}

final class TurnOnWrongPassphrase extends TurnOn {
  const TurnOnWrongPassphrase();
}

final class TurnOnCancelled extends TurnOn {
  const TurnOnCancelled();
}

/// Not turned on: [reason] from the engine for the user (data made by a newer app), or else [problem].
final class TurnOnFailed extends TurnOn {
  const TurnOnFailed({this.reason, required this.problem});
  final String? reason;
  final SyncProblem problem;
}

/// A device of the library: its [name] (the model), when it [lastSynced], and whether it
/// is [thisDevice].
typedef SyncDevice = ({String name, DateTime lastSynced, bool thisDevice});
