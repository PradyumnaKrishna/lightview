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

  unknown;

  /// Offline and unknown pass on their own, as the next sync tries again.
  bool get needsOwner => this != offline && this != unknown;
}

/// Whether this phone keeps its choices in step through Drive ([on]), when it last
/// finished a sync ([lastSynced], null before the first), why the last one didn't
/// finish cleanly ([problem], null when it did). The run under way, and how far it is,
/// come with the library's status (`LibraryStatus.running`).
final class SyncStatus {
  const SyncStatus({
    required this.on,
    this.lastSynced,
    this.problem,
    this.problemDevice,
    this.unlocking = false,
    this.needsKey = false,
  });

  static const off = SyncStatus(on: false);

  final bool on;
  final DateTime? lastSynced;
  final SyncProblem? problem;

  /// The device [problem] is about, when it is about one (a rollback, an update needed).
  final String? problemDevice;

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

enum TurnOnRefusal { newerApp, damaged }

final class TurnOnRefused extends TurnOn {
  const TurnOnRefused(this.refusal);
  final TurnOnRefusal refusal;
}

final class TurnOnFailed extends TurnOn {
  const TurnOnFailed(this.problem);
  final SyncProblem problem;
}

/// A sync problem the user must see, with the device it is about, if any.
typedef SyncTrouble = ({SyncProblem problem, String? device});

/// A device of the library: its ID ([stream]), [name], when it [lastSynced], whether it is
/// [thisDevice], and whether it was not seen for months ([stale]: the user may remove it).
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

/// Removed; the recovery key stays.
final class DeviceRemoved extends RemoveDevice {
  const DeviceRemoved();
}

/// Removed, and the library's key replaced without it under a new recovery key,
/// [passphrase], to show the user once; the other devices take it on their own.
final class DeviceRemovedNewKey extends RemoveDevice {
  const DeviceRemovedNewKey(this.passphrase);
  final String passphrase;
}

/// Removed, and the recovery key replaced, but this phone couldn't keep the new one's
/// text (the screen lock wasn't passed shortly before), so it can't be shown here.
final class DeviceRemovedKeyUnknown extends RemoveDevice {
  const DeviceRemovedKeyUnknown();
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
