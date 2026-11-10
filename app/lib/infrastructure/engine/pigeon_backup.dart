// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/backup.dart';
import '../../domain/models/outcome.dart';
import 'clients.dart';
import 'pigeon/backup.g.dart' as pigeon;

/// Backups and restoring them over contract v2: the only code that imports the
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
  Future<bool> passphraseKnown() => _api.passphraseKnown();

  @override
  Future<PassphraseRead> passphrase() async => switch (await _api.passphrase()) {
    pigeon.PassphraseShownMessage(:final text) => PassphraseShown(text),
    pigeon.PassphraseLockedMessage() => const PassphraseLocked(),
    pigeon.PassphraseUnknownMessage() => const PassphraseUnknown(),
  };

  @override
  Future<Map<BackupLevel, int>> backupSizes() async {
    final m = await _api.backupSizes();
    return {BackupLevel.data: m.data, BackupLevel.details: m.details, BackupLevel.complete: m.complete};
  }

  /// Listens to the engine's pushed progress, starts the backup, and ends with its outcome.
  @override
  Stream<BackupEvent> backUp(BackupLevel level, {required bool encrypt}) {
    final events = StreamController<BackupEvent>();
    StreamSubscription<pigeon.BackupProgressMessage>? progress;
    events
      ..onListen = () {
        // Listened to first: the engine sends the progress it holds now, so none is missed.
        progress = pigeon.backupProgress().listen((p) => events.add(BackupWriting(p.done, p.total)));
        unawaited(_end(level, encrypt, events, () async => progress?.cancel()));
      }
      ..onCancel = () => progress?.cancel();
    return events.stream;
  }

  /// Runs the backup and adds its outcome to [events] as the last event, once
  /// [stopProgress] stopped the progress before it, then closes them.
  Future<void> _end(
    BackupLevel level,
    bool encrypt,
    StreamController<BackupEvent> events,
    Future<void> Function() stopProgress,
  ) async {
    try {
      final end = await _api.backUp(switch (level) {
        BackupLevel.data => pigeon.BackupLevelMessage.data,
        BackupLevel.details => pigeon.BackupLevelMessage.details,
        BackupLevel.complete => pigeon.BackupLevelMessage.complete,
      }, encrypt);
      await stopProgress();
      events.add(switch (end) {
        pigeon.BackupSavedMessage(:final path) => BackupSaved(path),
        // The page sets the passphrase before an encrypted backup, so this is not expected.
        pigeon.BackupNeedsPassphraseMessage() => const BackupFailed(Cause.unknown),
        pigeon.BackupFailedMessage(:final cause) => BackupFailed(_cause(cause)),
      });
    } on Object catch (e, s) {
      await stopProgress();
      events.addError(e, s);
    } finally {
      await events.close();
    }
  }

  @override
  Stream<({int read, int total})> restoreProgress() =>
      pigeon.restoreProgress().map((p) => (read: p.done, total: p.total));

  @override
  Future<Outcome<PickedFile>> pickRestoreFile() async => switch (await _api.pickRestoreFile()) {
    null => const Cancelled(),
    final f => Done((uri: f.uri, name: f.name)),
  };

  @override
  Future<RestoreFile> inspect(PickedFile file, {String? passphrase}) async =>
      _file(await _api.inspect(file.uri, passphrase));

  @override
  Future<Outcome<RestoreReport>> restore(PickedFile file, {String? passphrase}) async =>
      switch (await _api.restore(file.uri, passphrase)) {
        final pigeon.RestoredMessage m => Done((
          marks: m.marks,
          albums: m.albums,
          inLibrary: m.inLibrary,
          waiting: m.waiting,
          contents: m.contents,
          skipped: m.skipped,
        )),
        pigeon.RestoreRefusedMessage(:final file) => Failed(_refusal(file)),
      };

  static RestoreFile _file(pigeon.RestoreFileMessage m) => switch (m) {
    pigeon.BackupFileMessage() => BackupFile(
      made: DateTime.fromMillisecondsSinceEpoch(m.made),
      bytes: m.bytes,
      level: switch (m.level) {
        pigeon.BackupLevelMessage.data => BackupLevel.data,
        pigeon.BackupLevelMessage.details => BackupLevel.details,
        pigeon.BackupLevelMessage.complete => BackupLevel.complete,
      },
      device: m.device,
      appVersion: m.appVersion,
      folders: m.folders,
      choices: m.choices,
      contents: m.contents,
    ),
    pigeon.LockedFileMessage(:final wrong) => LockedFile(wrong: wrong),
    pigeon.UnusableFileMessage(:final reason, :final cause) => UnusableFile(reason: reason, cause: _cause(cause)),
  };

  /// Why a file inspected a moment ago was refused now: changed meanwhile, or unreadable.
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
