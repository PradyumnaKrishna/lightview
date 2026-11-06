// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import 'clients.dart';
import 'pigeon/backup.g.dart' as pigeon;

/// Backups, choices files and restoring over contract v2: the only code that imports the
/// backup Pigeon file.
class PigeonBackup implements BackupClient {
  /// [api] is the generated one; tests pass a fake.
  PigeonBackup([pigeon.BackupApi? api]) : _api = api ?? pigeon.BackupApi();

  final pigeon.BackupApi _api;

  @override
  Future<String> backupFolder() => _api.backupFolder();

  @override
  Future<bool> hasPassphrase() => _api.hasPassphrase();

  @override
  Future<String> newPassphrase() => _api.newPassphrase();

  @override
  Future<void> setPassphrase(String passphrase) => _api.setPassphrase(passphrase);

  @override
  Future<Map<BackupKind, int>> backupSizes() async {
    final m = await _api.backupSizes();
    return {
      BackupKind.library: m.library,
      BackupKind.libraryAndPreviews: m.libraryAndPreviews,
      BackupKind.choices: m.choices,
    };
  }

  /// Starts the backup, then reports its progress twice a second until it ends.
  @override
  Stream<BackupEvent> backUp(BackupKind kind) async* {
    var ended = false;
    final end = _api
        .backUp(switch (kind) {
          BackupKind.library => pigeon.BackupKindMessage.library,
          BackupKind.libraryAndPreviews => pigeon.BackupKindMessage.libraryAndPreviews,
          BackupKind.choices => pigeon.BackupKindMessage.choices,
        })
        .whenComplete(() => ended = true);
    while (!ended) {
      if (await _api.backupProgress() case final p?) yield BackupCopying(p.written, p.total);
      await Future.any([end, Future<void>.delayed(const Duration(milliseconds: 500))]);
    }
    yield switch (await end) {
      pigeon.BackupSavedMessage(:final path) => BackupSaved(path),
      // The page sets the passphrase before backing up, so this is not expected.
      pigeon.BackupNeedsPassphraseMessage() => const BackupFailed(Cause.unknown),
      pigeon.BackupFailedMessage(:final cause) => BackupFailed(_cause(cause)),
    };
  }

  @override
  Future<Outcome<PickedFile>> pickRestoreFile() async => switch (await _api.pickRestoreFile()) {
    null => const Cancelled(),
    final f => Done((uri: f.uri, name: f.name)),
  };

  @override
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase}) async =>
      _file(await _api.inspect(file.uri, passphrase));

  @override
  Future<Outcome<ChoicesReport>> importChoices(PickedFile file, {String? passphrase}) async =>
      switch (await _api.importChoices(file.uri, passphrase)) {
        pigeon.ImportedMessage(:final marks, :final albums, :final inLibrary, :final waiting, :final skipped) => Done((
          marks: marks,
          albums: albums,
          inLibrary: inLibrary,
          waiting: waiting,
          skipped: skipped,
        )),
        pigeon.ImportRefusedMessage(:final file) => Failed(_refusal(file)),
      };

  @override
  Future<({int read, int total})?> restoreProgress() async {
    final p = await _api.restoreProgress();
    return p == null ? null : (read: p.written, total: p.total);
  }

  @override
  Future<Outcome<void>> stageRestore(PickedFile file, {String? passphrase}) async =>
      switch (await _api.stageRestore(file.uri, passphrase)) {
        pigeon.StagedMessage() => const Done(null),
        pigeon.StageRefusedMessage(:final file) => Failed(_refusal(file)),
      };

  static RestoreFile _file(pigeon.RestoreFileMessage m) => switch (m) {
    pigeon.ChoicesFileMessage(:final marks, :final albums) => ChoicesFile(marks: marks, albums: albums),
    pigeon.FullBackupMessage() => FullBackup(
      made: DateTime.fromMillisecondsSinceEpoch(m.made),
      bytes: m.bytes,
      withPreviews: m.withPreviews,
      folders: m.folders,
      match: switch (m.match) {
        pigeon.FolderMatchMessage.same => FolderMatch.same,
        pigeon.FolderMatchMessage.different => FolderMatch.different,
        pigeon.FolderMatchMessage.unknown => FolderMatch.unknown,
      },
      fromPreviousApp: m.fromPreviousApp,
    ),
    pigeon.LockedFileMessage(:final wrong) => LockedFile(wrong: wrong),
    pigeon.UnusableFileMessage(:final damaged) => UnusableFile(damaged: damaged),
  };

  /// Why a file inspected a moment ago was refused now: changed meanwhile, or no room to extract it.
  static Cause _refusal(pigeon.RestoreFileMessage m) => switch (m) {
    pigeon.UnusableFileMessage(:final cause) => _cause(cause),
    _ => Cause.unreadable,
  };

  static Cause _cause(pigeon.CauseMessage c) => switch (c) {
    pigeon.CauseMessage.offline => Cause.offline,
    pigeon.CauseMessage.signedOut => Cause.signedOut,
    pigeon.CauseMessage.noPermission => Cause.noPermission,
    pigeon.CauseMessage.noSpace => Cause.noSpace,
    pigeon.CauseMessage.unreadable => Cause.unreadable,
    pigeon.CauseMessage.unknown => Cause.unknown,
  };
}
