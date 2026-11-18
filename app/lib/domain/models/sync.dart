// SPDX-License-Identifier: GPL-3.0-or-later
import 'backup.dart';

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

  /// Nothing was undone here, but newer changes from [SyncStatus.problemDevice] may be missing.
  rollback,

  needsUpdate,

  /// The library's data in Drive was deleted, from [SyncStatus.problemDevice] at
  /// [SyncStatus.problemAt] when known: nothing is written to it from here, and the choices
  /// here stay. Turning sync off and on starts again.
  libraryDeleted,

  /// The library's data is gone from Drive, with no word of who deleted it: nothing is put
  /// back from here. Turning sync off and on starts again.
  libraryGone,

  unknown;

  /// Offline and unknown pass on their own, as the next sync tries again.
  bool get needsOwner => this != offline && this != unknown;
}

/// What the user asked of the library that background work does ([SyncIntent]).
enum SyncIntentKind { turnOn, remove, changeKey, restore, revert }

/// A user's ask not done yet: its [id] (to cancel it, [SyncClient.cancelIntent]), [kind],
/// what it is about ([target]: a device's stream, or a copy's id), why its last try failed
/// ([problem]), and whether it [failed] for good: it is then never tried again, and stays
/// until cancelled. One not failed is tried again on its own.
typedef SyncIntent = ({int id, SyncIntentKind kind, String? target, SyncProblem? problem, bool failed});

final class SyncStatus {
  const SyncStatus({
    required this.on,
    this.lastSynced,
    this.problem,
    this.problemDevice,
    this.problemAt,
    this.unlocking = false,
    this.needsKey = false,
    this.intents = const [],
    this.keyReplaced = false,
  });

  static const off = SyncStatus(on: false);

  final bool on;
  final DateTime? lastSynced;
  final SyncProblem? problem;

  final String? problemDevice;

  /// When [problem] happened, when it says (the library deleted).
  final DateTime? problemAt;

  final bool unlocking;

  final bool needsKey;

  final List<SyncIntent> intents;

  /// Set until the user is shown the newer key another device asked for.
  final bool keyReplaced;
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

enum TurnOnRefusal { newerApp, damaged }

final class TurnOnRefused extends TurnOn {
  const TurnOnRefused(this.refusal);
  final TurnOnRefusal refusal;
}

final class TurnOnFailed extends TurnOn {
  const TurnOnFailed(this.problem);
  final SyncProblem problem;
}

/// A sync problem the user must see, with the device it is about and when, if it says.
typedef SyncTrouble = ({SyncProblem problem, String? device, DateTime? at});

/// A device being removed stays listed until gone; [SyncStatus.intents] holds the ask.
typedef SyncDevice = ({String stream, String name, DateTime lastSynced, bool thisDevice, bool stale});

/// A dated copy in Drive (the automatic backup): its [id], when it was made ([at], by the
/// maker's clock), the [device] that made it, its [level] and size, and whether this device
/// made it.
typedef SyncCopy = ({String id, DateTime at, String device, BackupLevel level, int bytes, bool thisDevice});

sealed class Devices {
  const Devices();
}

final class DevicesListed extends Devices {
  const DevicesListed(this.devices);
  final List<SyncDevice> devices;
}

/// Devices are sealed in Drive, so the recovery key comes first.
final class DevicesNeedKey extends Devices {
  const DevicesNeedKey();
}

sealed class RemoveDevice {
  const RemoveDevice();
}

/// The recovery key stays: the library doesn't change keys yet.
final class DeviceRemoved extends RemoveDevice {
  const DeviceRemoved();
}

/// [passphrase] is the new recovery key, already this device's; the others take it on their own.
final class DeviceRemovedNewKey extends RemoveDevice {
  const DeviceRemovedNewKey(this.passphrase);
  final String passphrase;
}

final class RemoveDeviceFailed extends RemoveDevice {
  const RemoveDeviceFailed(this.problem);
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

/// In bytes; all but [total] are 0 before this device has joined. [free] is null when Drive
/// gives no limit or won't say.
typedef DriveSpace = ({int total, int choices, int details, int previews, int copies, int? free});
