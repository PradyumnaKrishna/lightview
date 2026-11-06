// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: backups, choices files and restoring. Regenerate: dart run pigeon --input pigeons/backup.dart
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

enum BackupKindMessage { library, libraryAndPreviews, choices }

/// About how many bytes each kind of backup writes.
class BackupSizesMessage {
  BackupSizesMessage({required this.library, required this.libraryAndPreviews, required this.choices});
  int library;
  int libraryAndPreviews;
  int choices;
}

sealed class BackupEndMessage {}

/// [path] as the user finds it, such as Downloads/Light View/…
class BackupSavedMessage extends BackupEndMessage {
  BackupSavedMessage({required this.path});
  String path;
}

/// No passphrase is set yet: the user sets one first.
class BackupNeedsPassphraseMessage extends BackupEndMessage {}

/// No partial file is left.
class BackupFailedMessage extends BackupEndMessage {
  BackupFailedMessage({required this.cause});
  CauseMessage cause;
}

/// Bytes written of [total] (0 while the databases are copied).
class BackupProgressMessage {
  BackupProgressMessage({required this.written, required this.total});
  int written;
  int total;
}

class PickedFileMessage {
  PickedFileMessage({required this.uri, required this.name});
  String uri;
  String name;
}

sealed class RestoreFileMessage {}

class ChoicesFileMessage extends RestoreFileMessage {
  ChoicesFileMessage({required this.marks, required this.albums});
  int marks;
  int albums;
}

/// How a backup's folders stand to this phone's: the same (or a phone with none yet),
/// others, or not named in the backup (older ones).
enum FolderMatchMessage { same, different, unknown }

/// A full backup; [made] in epoch ms; [folders] by name.
class FullBackupMessage extends RestoreFileMessage {
  FullBackupMessage({
    required this.made,
    required this.bytes,
    required this.withPreviews,
    required this.folders,
    required this.match,
    required this.fromPreviousApp,
  });
  int made;
  int bytes;
  bool withPreviews;
  List<String> folders;
  FolderMatchMessage match;
  bool fromPreviousApp;
}

class LockedFileMessage extends RestoreFileMessage {
  LockedFileMessage({required this.wrong});
  bool wrong;
}

/// Not a backup or choices file, or a damaged one ([damaged]), or one that couldn't be
/// read for [cause] (no space to extract it, say).
class UnusableFileMessage extends RestoreFileMessage {
  UnusableFileMessage({required this.damaged, required this.cause});
  bool damaged;
  CauseMessage cause;
}

sealed class ImportMessage {}

/// What merging did: [marks] and [albums] added, [inLibrary] files matched, [waiting] not yet indexed.
class ImportedMessage extends ImportMessage {
  ImportedMessage({
    required this.marks,
    required this.albums,
    required this.inLibrary,
    required this.waiting,
    required this.skipped,
  });
  int marks;
  int albums;
  int inLibrary;
  int waiting;
  int skipped;
}

class ImportRefusedMessage extends ImportMessage {
  ImportRefusedMessage({required this.file});
  RestoreFileMessage file;
}

sealed class StageMessage {}

class StagedMessage extends StageMessage {}

class StageRefusedMessage extends StageMessage {
  StageRefusedMessage({required this.file});
  RestoreFileMessage file;
}

@HostApi()
abstract class BackupApi {
  /// Where backups are saved, as the user finds it in Files.
  String backupFolder();

  // Reads the Keystore-wrapped key: off the main thread.
  @async
  bool hasPassphrase();

  /// A new 30-digit passphrase to show once; nothing is kept until [setPassphrase].
  String newPassphrase();

  /// Keeps the key for [passphrase]: later backups need no prompt.
  @async
  void setPassphrase(String passphrase);

  @async
  BackupSizesMessage backupSizes();

  /// Writes a backup; progress meanwhile through [backupProgress].
  @async
  BackupEndMessage backUp(BackupKindMessage kind);

  /// How far the backup being written is; null when none is.
  BackupProgressMessage? backupProgress();

  /// How far the restore being staged is ([written] bytes of the file read); null when none is.
  BackupProgressMessage? restoreProgress();

  /// Null when nothing was picked.
  @async
  PickedFileMessage? pickRestoreFile();

  /// [passphrase] for a file this phone has no key for.
  @async
  RestoreFileMessage inspect(String uri, String? passphrase);

  @async
  ImportMessage importChoices(String uri, String? passphrase);

  /// Prepares a full backup to replace the library at the next start.
  @async
  StageMessage stageRestore(String uri, String? passphrase);
}
