// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/backup.dart';
import '../domain/models/outcome.dart';
import 'command.dart';
import 'engine_providers.dart';

/// [unknown]: set before passphrases were kept, so it can't be shown.
enum PassphraseState { none, unknown, known }

/// Only whether the passphrase is set and known is kept, never the passphrase itself.
final passphraseStateProvider = AsyncNotifierProvider.autoDispose<Passphrase, PassphraseState>(Passphrase.new);

class Passphrase extends AsyncNotifier<PassphraseState> {
  @override
  Future<PassphraseState> build() async {
    final backup = ref.watch(backupClientProvider);
    if (!await backup.hasPassphrase()) return PassphraseState.none;
    return await backup.passphraseKnown() ? PassphraseState.known : PassphraseState.unknown;
  }

  /// Kept only by [keep].
  Future<String> make() => ref.command((read) => read(backupClientProvider).newPassphrase());

  /// True when this phone can show it again.
  Future<bool> keep() =>
      ref.command((read) => read(backupClientProvider).setPassphrase(), refresh: [passphraseStateProvider]);

  /// Needs no unlock.
  Future<bool> known() => ref.command((read) => read(backupClientProvider).passphraseKnown());

  Future<PassphraseRead> read() async {
    final passphrase = await ref.command((read) => read(backupClientProvider).passphrase());
    if (passphrase is PassphraseUnknown) ref.container.invalidate(passphraseStateProvider);
    return passphrase;
  }
}

final backupSizesProvider = AsyncNotifierProvider.autoDispose<BackupFiles, Map<BackupLevel, int>>(BackupFiles.new);

class BackupFiles extends AsyncNotifier<Map<BackupLevel, int>> {
  @override
  Future<Map<BackupLevel, int>> build() => ref.watch(backupClientProvider).backupSizes();

  Stream<BackupEvent> backUp(BackupLevel level, {required bool encrypt}) =>
      ref.container.read(backupClientProvider).backUp(level, encrypt: encrypt);

  Future<void> cancelBackUp() => ref.container.read(backupClientProvider).cancelBackUp();

  Future<Outcome<PickedFile>> pickRestoreFile() => ref.command((read) => read(backupClientProvider).pickRestoreFile());

  Future<RestoreFile> inspect(PickedFile file, {String? passphrase}) =>
      ref.command((read) => read(backupClientProvider).inspect(file, passphrase: passphrase));

  /// A passphrase typed for [file] may become this phone's.
  Future<Restore> restore(PickedFile file, {String? passphrase}) => ref.command(
    (read) => read(backupClientProvider).restore(file, passphrase: passphrase),
    refresh: [passphraseStateProvider, backupSizesProvider],
  );

  Stream<({int read, int total})> restoreProgress() => ref.container.read(backupClientProvider).restoreProgress();
}
