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
enum SyncProblemMessage {
  signedOut,
  offline,
  noSpace,
  keyChanged,
  passphraseChanged,
  damaged,
  rollback,
  needsUpdate,
  libraryDeleted,
  libraryGone,
  unknown,
}

enum SyncIntentKindMessage { turnOn, remove, changeKey, restore, revert, deleteAll }

/// A user's ask the background work hasn't done yet: its [id] (to cancel it), [kind],
/// what it is about ([target]: a device's stream, or a copy's id), why its last try failed
/// ([problem]), and whether it [failed] for good: it is then never tried again, and stays
/// until cancelled.
class SyncIntentMessage {
  SyncIntentMessage({required this.id, required this.kind, this.target, this.problem, required this.failed});
  int id;
  SyncIntentKindMessage kind;
  String? target;
  SyncProblemMessage? problem;
  bool failed;
}

/// Whether sync is [on], when it last finished ([lastSynced], epoch ms) and its [problem],
/// with the device it is about ([problemDevice], for a rollback, an update needed, or the
/// library deleted) and when ([problemAt], epoch ms, for the library deleted).
/// The run under way, and how far it is, come with the library's status (status.dart).
/// While turning on: [unlocking] until it has joined, or [needsKey] when it waits for the
/// user's recovery key. [intents]: the user's asks not done yet, oldest first.
/// [keyReplaced]: the recovery key here replaced the user's, asked for on another device,
/// and they haven't been shown it since.
class SyncStatusMessage {
  SyncStatusMessage({
    required this.on,
    this.lastSynced,
    this.problem,
    this.problemDevice,
    this.problemAt,
    required this.unlocking,
    required this.needsKey,
    required this.intents,
    required this.keyReplaced,
  });
  bool on;
  int? lastSynced;
  SyncProblemMessage? problem;
  String? problemDevice;
  int? problemAt;
  bool unlocking;
  bool needsKey;
  List<SyncIntentMessage> intents;
  bool keyReplaced;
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

/// [lastSeen] in epoch ms; [stale] when not seen for months. One being removed stays listed until
/// Drive shows it gone.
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

/// [newKey]: when the library goes on under a new recovery key, its text, already this phone's, to
/// show the user now.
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

class DeleteDriveDataStartedMessage extends DeleteDriveDataMessage {}

/// Refused, nothing changed: [device], seen in the last 30 days, runs a build that would put
/// the data back; it must be updated, or backup turned off there, first.
class DeleteDriveDataRefusedMessage extends DeleteDriveDataMessage {
  DeleteDriveDataRefusedMessage({required this.device});
  String device;
}

class DeleteDriveDataCancelledMessage extends DeleteDriveDataMessage {}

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
  /// Returns at once: deriving the key takes seconds, in the background. [turnOnOutcome] says how it ended.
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

  /// Returns at once; the work runs in the background. A new recovery key, if the library needs one,
  /// is drawn right after the screen lock passed, so the app asks first.
  @async
  RemoveDeviceMessage removeDevice(String stream);

  /// Newest first; none while sync is off here.
  @async
  List<SyncCopyMessage> copies();

  /// Null once asked, else why not.
  @async
  SyncProblemMessage? restoreCopy(String id);

  /// Applied as new changes that sync. Null once asked, else why not.
  @async
  SyncProblemMessage? revertChoices(String id);

  /// Pending or failed; what it already did stays done.
  @async
  void cancelIntent(int id);

  /// Null when Drive can't be asked now (offline, or no leave for the folder yet).
  @async
  DriveSpaceMessage? driveSpace();

  @async
  DriveDataMessage driveData();

  /// Asked without the consent screen: a device that synced gave leave already. [DriveDataMessage.none]
  /// when leave was never given or the folder is empty.
  @async
  DriveDataMessage findDriveData();

  /// Asks to delete everything Light View keeps in Drive's hidden folder, turns sync off
  /// here and returns at once: the way out when the passphrase is lost. Asks for Google's
  /// leave for the folder first. The deletion runs in the background, as an intent.
  @async
  DeleteDriveDataMessage deleteDriveData();
}

@EventChannelApi()
abstract class SyncEvents {
  SyncStatusMessage syncStatus();
}
