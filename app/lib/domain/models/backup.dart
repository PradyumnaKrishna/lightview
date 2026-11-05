// SPDX-License-Identifier: GPL-3.0-or-later
import 'outcome.dart';

/// What Back up now saves.
enum BackupKind {
  /// Catalog, photo details, your choices and thumbnails: everything but previews.
  library,

  /// The same and the previews.
  libraryAndPreviews,

  /// Favorites, archive, hidden and albums, as JSON.
  choices,
}

/// A backup's progress, ending in [BackupSaved] or [BackupFailed].
sealed class BackupEvent {
  const BackupEvent();
}

final class BackupCopying extends BackupEvent {
  const BackupCopying(this.copied, this.total);
  final int copied;
  final int total;
}

final class BackupSaved extends BackupEvent {
  const BackupSaved(this.path);
  final String path;
}

final class BackupFailed extends BackupEvent {
  const BackupFailed(this.cause);
  final Cause cause;
}

/// Opened read-only.
typedef PickedFile = ({String uri, String name});

/// What a picked restore file is, read before anything changes.
sealed class RestoreFile {
  const RestoreFile();
}

/// Choices to merge: from a Light View export, older ones included.
final class ChoicesFile extends RestoreFile {
  const ChoicesFile({required this.marks, required this.albums});
  final int marks;
  final int albums;
}

/// A full backup: [folders] are the library folders it holds; [sameFolders] when they
/// are this phone's (otherwise the user is asked first).
final class FullBackup extends RestoreFile {
  const FullBackup({
    required this.made,
    required this.bytes,
    required this.withPreviews,
    required this.folders,
    required this.sameFolders,
    required this.fromPreviousApp,
  });
  final DateTime made;
  final int bytes;
  final bool withPreviews;
  final List<String> folders;
  final bool sameFolders;
  final bool fromPreviousApp;
}

/// Not a backup or choices file, or one too damaged to read: nothing changes.
final class UnusableFile extends RestoreFile {
  const UnusableFile({required this.damaged});
  final bool damaged;
}

/// What merging choices did.
typedef ChoicesReport = ({int marks, int albums, int inLibrary, int waiting, int skipped});
