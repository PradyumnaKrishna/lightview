// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: keeping choices in step across the library's devices through Drive's
// hidden app-data folder. Regenerate: dart run pigeon --input pigeons/sync.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/sync.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/sync/Sync.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.sync'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// Why the last sync didn't finish cleanly.
enum SyncProblemMessage { signedOut, offline, noSpace, keyChanged, passphraseChanged, damaged, unknown }

/// Whether sync is [on], when it last finished ([lastSynced], epoch ms), its [problem], and
/// while a run is under way, files read from other devices: [done] of [total].
class SyncStatusMessage {
  SyncStatusMessage({required this.on, this.lastSynced, this.problem, this.done, this.total});
  bool on;
  int? lastSynced;
  SyncProblemMessage? problem;
  int? done;
  int? total;
}

sealed class TurnOnMessage {}

/// [created] when this device started the library's data on Drive.
class TurnedOnMessage extends TurnOnMessage {
  TurnedOnMessage({required this.created});
  bool created;
}

class TurnOnNeedsPassphraseMessage extends TurnOnMessage {
  TurnOnNeedsPassphraseMessage({required this.libraryExists});
  bool libraryExists;
}

class TurnOnWrongPassphraseMessage extends TurnOnMessage {}

class TurnOnCancelledMessage extends TurnOnMessage {}

/// Not turned on: [reason] from the engine (data made by a newer app), or [problem].
class TurnOnFailedMessage extends TurnOnMessage {
  TurnOnFailedMessage({this.reason, required this.problem});
  String? reason;
  SyncProblemMessage problem;
}

/// A device of the library: its model, when it last synced (epoch ms), whether it is this one.
class SyncDeviceMessage {
  SyncDeviceMessage({required this.name, required this.lastSeen, required this.thisDevice});
  String name;
  int lastSeen;
  bool thisDevice;
}

sealed class DevicesMessage {}

class DevicesListedMessage extends DevicesMessage {
  DevicesListedMessage({required this.devices});
  List<SyncDeviceMessage> devices;
}

/// This phone has no leave for Light View's Drive folder yet: it comes with turning sync on.
class DevicesNoAccessMessage extends DevicesMessage {}

class DevicesUnreachableMessage extends DevicesMessage {
  DevicesUnreachableMessage({required this.problem});
  SyncProblemMessage problem;
}

enum DriveDataMessage { exists, none, unknown }

sealed class DeleteDriveDataMessage {}

/// Everything of Light View's in Drive is deleted ([files] files) and sync is off here.
class DriveDataDeletedMessage extends DeleteDriveDataMessage {
  DriveDataDeletedMessage({required this.files});
  int files;
}

class DeleteDriveDataCancelledMessage extends DeleteDriveDataMessage {}

/// Stopped part-way ([problem]); calling again deletes what is left.
class DeleteDriveDataFailedMessage extends DeleteDriveDataMessage {
  DeleteDriveDataFailedMessage({required this.problem});
  SyncProblemMessage problem;
}

@HostApi()
abstract class SyncApi {

  /// Asks for Google's leave to use the hidden folder (once), then joins or starts the
  /// library's data with this device's passphrase key or [passphrase], then syncs.
  @async
  TurnOnMessage turnOn(String? passphrase);

  /// The data on Drive and this device's choices stay.
  @async
  void turnOff();

  @async
  SyncStatusMessage syncNow();

  /// Stops before the next file; what was brought in stays.
  @async
  void cancelSync();

  /// Every device of the library that keeps its choices in step.
  @async
  DevicesMessage devices();

  @async
  DriveDataMessage driveData();

  /// Asked without the consent screen: a device that synced gave leave already. [DriveDataMessage.none]
  /// when leave was never given or the folder is empty.
  @async
  DriveDataMessage findDriveData();

  /// Deletes everything Light View keeps in Drive's hidden folder and turns sync off here:
  /// the way out when the passphrase is lost. Asks for Google's leave for the folder first.
  @async
  DeleteDriveDataMessage deleteDriveData();
}

@EventChannelApi()
abstract class SyncEvents {
  SyncStatusMessage syncStatus();
}
