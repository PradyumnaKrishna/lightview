// SPDX-License-Identifier: GPL-3.0-or-later

/// Why the last sync of the user's choices didn't finish cleanly.
enum SyncProblem {
  signedOut,

  offline,

  noSpace,

  keyChanged,

  /// Another device changed the backup passphrase: this phone still syncs, but shows and
  /// backs up with the old one until the user enters the new one.
  passphraseChanged,

  damaged,

  unknown;

  /// Offline and unknown pass on their own, as the next sync tries again.
  bool get needsOwner => this != offline && this != unknown;
}

/// Whether this phone keeps its choices in step through Drive ([on]), when it last
/// finished a sync ([lastSynced], null before the first), why the last one didn't
/// finish cleanly ([problem], null when it did). The run under way, and how far it is,
/// come with the library's status (`LibraryStatus.running`).
final class SyncStatus {
  const SyncStatus({required this.on, this.lastSynced, this.problem, this.unlocking = false, this.needsKey = false});

  static const off = SyncStatus(on: false);

  final bool on;
  final DateTime? lastSynced;
  final SyncProblem? problem;

  final bool unlocking;

  final bool needsKey;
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

sealed class Devices {
  const Devices();
}

final class DevicesListed extends Devices {
  const DevicesListed(this.devices);
  final List<SyncDevice> devices;
}

/// This phone has no leave for Light View's folder in Drive yet: turning sync on asks for it.
final class DevicesNoAccess extends Devices {
  const DevicesNoAccess();
}

/// Drive couldn't be asked, for [problem].
final class DevicesUnreachable extends Devices {
  const DevicesUnreachable(this.problem);
  final SyncProblem problem;
}

/// The way out when the passphrase is lost.
sealed class DeleteDriveData {
  const DeleteDriveData();
}

/// Everything Light View kept in its Drive folder is deleted ([files] files), and sync is off here.
final class DriveDataDeleted extends DeleteDriveData {
  const DriveDataDeleted({required this.files});
  final int files;
}

final class DeleteDriveDataCancelled extends DeleteDriveData {
  const DeleteDriveDataCancelled();
}

/// Stopped part-way for [problem]; deleting again deletes what is left.
final class DeleteDriveDataFailed extends DeleteDriveData {
  const DeleteDriveDataFailed(this.problem);
  final SyncProblem problem;
}
