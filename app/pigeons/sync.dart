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
enum SyncProblemMessage { signedOut, offline, noSpace, keyChanged, damaged, unknown }

/// Whether sync is [on], when it last finished ([lastSynced], epoch ms), and its [problem].
class SyncStatusMessage {
  SyncStatusMessage({required this.on, this.lastSynced, this.problem});
  bool on;
  int? lastSynced;
  SyncProblemMessage? problem;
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

@HostApi()
abstract class SyncApi {
  @async
  SyncStatusMessage status();

  /// Asks for Google's leave to use the hidden folder (once), then joins or starts the
  /// library's data with this device's passphrase key or [passphrase], then syncs.
  @async
  TurnOnMessage turnOn(String? passphrase);

  /// Stops syncing here; the data on Drive and this device's choices stay.
  void turnOff();

  @async
  SyncStatusMessage syncNow();

  /// Every device of the library; empty when Drive can't be reached.
  @async
  List<SyncDeviceMessage> devices();
}
