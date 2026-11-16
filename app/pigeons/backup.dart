// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: backups and restoring them. Regenerate: dart run pigeon --input pigeons/backup.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/backup.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/backup/Backup.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.backup'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum CauseMessage { offline, signedOut, noPermission, noSpace, unreadable, unknown }

enum BackupLevelMessage { data, details, complete }

/// Estimates, uncompressed.
class BackupSizesMessage {
  BackupSizesMessage({required this.data, required this.details, required this.complete});
  int data;
  int details;
  int complete;
}

sealed class BackupEndMessage {}

/// [path] as the user finds it, such as Downloads/Light View/…
class BackupSavedMessage extends BackupEndMessage {
  BackupSavedMessage({required this.path});
  String path;
}

class BackupNeedsPassphraseMessage extends BackupEndMessage {}

/// No partial file is left.
class BackupFailedMessage extends BackupEndMessage {
  BackupFailedMessage({required this.cause});
  CauseMessage cause;
}

class BackupProgressMessage {
  BackupProgressMessage({required this.done, required this.total});
  int done;
  int total;
}

class PickedFileMessage {
  PickedFileMessage({required this.uri, required this.name});
  String uri;
  String name;
}

sealed class RestoreFileMessage {}

/// A backup this app can restore: [made] in epoch ms, by [device] running Light View
/// [appVersion]; [folders] by name; [marks] its choices (operations), [contents] files' data.
class BackupFileMessage extends RestoreFileMessage {
  BackupFileMessage({
    required this.made,
    required this.bytes,
    required this.level,
    required this.device,
    required this.appVersion,
    required this.folders,
    required this.choices,
    required this.contents,
  });
  int made;
  int bytes;
  BackupLevelMessage level;
  String device;
  String appVersion;
  List<String> folders;
  int choices;
  int contents;
}

class LockedFileMessage extends RestoreFileMessage {
  LockedFileMessage({required this.wrong});
  bool wrong;
}

/// Why a file can't be restored: not a Light View backup, made by a newer Light View or by
/// an early one, damaged, or with a part missing (its choices).
enum BackupRefusalMessage { notABackup, madeByNewer, madeBefore050, damaged, incomplete }

/// Not a backup this app restores, for [refusal].
class RefusedFileMessage extends RestoreFileMessage {
  RefusedFileMessage({required this.refusal});
  BackupRefusalMessage refusal;
}

/// The file couldn't be read, for [cause].
class UnreadableFileMessage extends RestoreFileMessage {
  UnreadableFileMessage({required this.cause});
  CauseMessage cause;
}

sealed class RestoreMessage {}

class RestoredMessage extends RestoreMessage {
  RestoredMessage({
    required this.marks,
    required this.albums,
    required this.inLibrary,
    required this.waiting,
    required this.contents,
    required this.skipped,
  });
  int marks;
  int albums;
  int inLibrary;
  int waiting;
  int contents;
  int skipped;
}

class RestoreRefusedMessage extends RestoreMessage {
  RestoreRefusedMessage({required this.file});
  RestoreFileMessage file;
}

sealed class PassphraseReadMessage {}

class PassphraseShownMessage extends PassphraseReadMessage {
  PassphraseShownMessage({required this.text});
  String text;
}

/// The key's text is readable only within two minutes of the user unlocking the screen lock.
class PassphraseLockedMessage extends PassphraseReadMessage {}

/// Set before keys were kept, or lost with the screen lock.
class PassphraseUnknownMessage extends PassphraseReadMessage {}

@HostApi()
abstract class BackupApi {
  /// Where backups are saved, as the user finds it in Files.
  @async
  String backupFolder();

  // Reads the Keystore-wrapped key: off the main thread.
  @async
  bool hasPassphrase();

  /// Nothing is kept until [setPassphrase].
  @async
  String newPassphrase();

  /// Makes the recovery key [newPassphrase] gave last the backup passphrase, kept on this
  /// phone; Drive's keyring is wrapped with it when sync is on. Only a key the engine made
  /// is ever set; nothing changes when none was given since. True when this phone knows
  /// its recovery key afterwards: its text is kept only within two minutes of the user
  /// unlocking, so the app asks right before.
  @async
  bool setPassphrase();

  /// No unlock needed.
  @async
  bool passphraseKnown();

  /// Readable only for two minutes after the user unlocked with the screen lock.
  @async
  PassphraseReadMessage passphrase();

  @async
  BackupSizesMessage backupSizes();

  @async
  BackupEndMessage backUp(BackupLevelMessage level, bool encrypt);

  /// Null when nothing was picked.
  @async
  PickedFileMessage? pickRestoreFile();

  /// [passphrase] for a file this phone has no key for.
  @async
  RestoreFileMessage inspect(String uri, String? passphrase);

  /// Nothing is replaced, and no restart is needed.
  @async
  RestoreMessage restore(String uri, String? passphrase);
}

/// At most four times a second. One listener per stream.
@EventChannelApi()
abstract class BackupEvents {
  /// How far the backup being written is.
  BackupProgressMessage backupProgress();

  /// How far the restore being merged is: [BackupProgressMessage.written] bytes of the file read.
  BackupProgressMessage restoreProgress();
}
