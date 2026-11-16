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
enum SyncProblemMessage { signedOut, offline, noSpace, keyChanged, passphraseChanged, damaged, rollback, needsUpdate, unknown }

/// Whether sync is [on], when it last finished ([lastSynced], epoch ms) and its [problem],
/// with the device it is about ([problemDevice], for a rollback or an update needed).
/// The run under way, and how far it is, come with the library's status (status.dart).
/// While turning on: [unlocking] until it has joined, or [needsKey] when it waits for the
/// user's recovery key.
class SyncStatusMessage {
  SyncStatusMessage({
    required this.on,
    this.lastSynced,
    this.problem,
    this.problemDevice,
    required this.unlocking,
    required this.needsKey,
  });
  bool on;
  int? lastSynced;
  SyncProblemMessage? problem;
  String? problemDevice;
  bool unlocking;
  bool needsKey;
}

sealed class TurnOnMessage {}

/// The engine joins in the background; [SyncApi.turnOnOutcome] says how it ended.
class TurnOnStartedMessage extends TurnOnMessage {}

class TurnOnWaitingMessage extends TurnOnMessage {}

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

enum TurnOnRefusalMessage { newerApp, damaged }

class TurnOnRefusedMessage extends TurnOnMessage {
  TurnOnRefusedMessage({required this.refusal});
  TurnOnRefusalMessage refusal;
}

class TurnOnFailedMessage extends TurnOnMessage {
  TurnOnFailedMessage({required this.problem});
  SyncProblemMessage problem;
}

/// A device of the library: its ID ([stream]), name, when it was last seen (epoch ms),
/// whether it is this one, and whether it was not seen for months ([stale]).
class SyncDeviceMessage {
  SyncDeviceMessage({
    required this.stream,
    required this.name,
    required this.lastSeen,
    required this.thisDevice,
    required this.stale,
  });
  String stream;
  String name;
  int lastSeen;
  bool thisDevice;
  bool stale;
}

sealed class DevicesMessage {}

class DevicesListedMessage extends DevicesMessage {
  DevicesListedMessage({required this.devices});
  List<SyncDeviceMessage> devices;
}

/// Device entries are sealed, so the recovery key comes first.
class DevicesNeedKeyMessage extends DevicesMessage {}

sealed class RemoveDeviceMessage {}

/// Removed. When the library's key was replaced without the device, under a new recovery
/// key, [keyChanged]; [newKey] is that key's text, to show the user once, unless this
/// phone couldn't keep it (the screen lock wasn't passed shortly before).
class DeviceRemovedMessage extends RemoveDeviceMessage {
  DeviceRemovedMessage({required this.keyChanged, this.newKey});
  bool keyChanged;
  String? newKey;
}

class RemoveDeviceFailedMessage extends RemoveDeviceMessage {
  RemoveDeviceFailedMessage({required this.problem});
  SyncProblemMessage problem;
}

enum CopyLevelMessage { data, details, complete }

/// [at] in epoch ms.
class SyncCopyMessage {
  SyncCopyMessage({
    required this.id,
    required this.at,
    required this.device,
    required this.level,
    required this.bytes,
    required this.thisDevice,
  });
  String id;
  int at;
  String device;
  CopyLevelMessage level;
  int bytes;
  bool thisDevice;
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

/// In bytes; all but [total] are 0 before this device has joined. [free] null when Drive gives no limit
/// or won't say.
class DriveSpaceMessage {
  DriveSpaceMessage({
    required this.total,
    required this.choices,
    required this.details,
    required this.previews,
    required this.copies,
    this.free,
  });
  int total;
  int choices;
  int details;
  int previews;
  int copies;
  int? free;
}

@HostApi()
abstract class SyncApi {

  /// Asks for Google's leave to use the hidden folder (once), checks [passphrase]'s form,
  /// then asks the engine to join or start the library's data with this device's
  /// passphrase key or [passphrase], and returns [TurnOnStartedMessage] at once: deriving
  /// the key takes seconds, in the background. [turnOnOutcome] says how it ended.
  @async
  TurnOnMessage turnOn(String? passphrase);

  /// [TurnOnWaitingMessage] while joining waits for the phone.
  @async
  TurnOnMessage turnOnOutcome();

  /// The data on Drive and this device's choices stay.
  @async
  void turnOff();

  @async
  SyncStatusMessage syncNow();

  @async
  void backUpNow();

  /// Stops before the next file; what was brought in stays.
  @async
  void cancelSync();

  /// As each last said when this phone synced.
  @async
  DevicesMessage devices();

  /// Removes device [stream] from the library: its entry and dated copies in Drive are
  /// deleted, and the library's key may be replaced under a new recovery key, which this
  /// phone keeps only shortly after the screen lock passed (the app asks first).
  @async
  RemoveDeviceMessage removeDevice(String stream);

  /// Newest first; none while sync is off here.
  @async
  List<SyncCopyMessage> copies();

  /// Restores from copy [id]: its choices merged now, its items fetched for listed files
  /// in the background. Null once started, else why not.
  @async
  SyncProblemMessage? restoreCopy(String id);

  /// Makes the choices what copy [id] says, by new changes that sync. Null once done, else why not.
  @async
  SyncProblemMessage? revertChoices(String id);

  /// Null when Drive can't be asked now (offline, or no leave for the folder yet).
  @async
  DriveSpaceMessage? driveSpace();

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
