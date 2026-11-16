// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';

enum Joined {
  on,

  /// Cancelled, or failed and the user was told why: nothing changed.
  stopped,

  forgot,
}

/// Turns sync on, joining the library's data in Drive or starting it: with this phone's
/// passphrase, a new one made and shown when there is none, or the library's, asked until
/// right or cancelled. Backup's switch and the first run on a new device both join with it.
///
/// [askFirst] asks for the library's passphrase before trying: it was changed on another
/// device while sync is on, and joining with it makes it this phone's. [offerForgot] adds
/// "Forgot recovery key?" under the field, which ends with [Joined.forgot]. A failure is
/// told here before [Joined.stopped] returns.
///
/// Each try comes right after the credential ([unlockedToKeep]): the engine reads this
/// phone's recovery key, or keeps the one typed, only shortly after an unlock. A failed
/// credential stops, as cancelling does.
Future<Joined> joinSync(BuildContext context, WidgetRef ref, {required bool askFirst, bool offerForgot = true}) async {
  // Read once: the page may go while a dialog is open.
  final sync = ref.read(syncClientProvider);
  final backup = ref.read(backupClientProvider);
  final device = ref.read(deviceClientProvider);
  Future<TurnOn> turnOn([String? passphrase]) async =>
      await unlockedToKeep(device, 'Back up to Drive') ? sync.turnOn(passphrase: passphrase) : const TurnOnCancelled();
  var outcome = askFirst ? const TurnOnNeedsPassphrase(libraryExists: true) : await turnOn();
  var made = false;
  while (true) {
    if (!context.mounted) return Joined.stopped;
    String? passphrase;
    switch (outcome) {
      case TurnedOn():
        return Joined.on;
      case TurnOnCancelled():
        return Joined.stopped;
      case TurnOnRefused(:final refusal):
        await tell(
          context,
          title: 'Couldn\'t turn on backup',
          message: switch (refusal) {
            TurnOnRefusal.newerApp =>
              'Light View\'s data in Drive was made by a newer version of Light View. Update the app first.',
            TurnOnRefusal.damaged => 'Light View\'s data in Drive is damaged, so this phone can\'t join it.',
          },
        );
        return Joined.stopped;
      case TurnOnFailed(:final problem):
        await tell(context, title: 'Couldn\'t turn on backup', message: BackupStrings.syncProblem(problem));
        return Joined.stopped;
      // Asked again after a passphrase was made would loop; the engine is not expected to.
      case TurnOnNeedsPassphrase(libraryExists: false) when made:
        await tell(context, title: 'Couldn\'t turn on backup', message: BackupStrings.syncProblem(SyncProblem.unknown));
        return Joined.stopped;
      case TurnOnNeedsPassphrase(libraryExists: false):
        if (!await makePassphrase(context, device: device, backup: backup)) return Joined.stopped;
        made = true;
      case TurnOnNeedsPassphrase() || TurnOnWrongPassphrase():
        var forgot = false;
        passphrase = await askPassphrase(
          context,
          device: device,
          message: askFirst
              ? 'It was changed on another device.'
              : 'Find it on your other device, in Settings › Library › Backup.',
          error: outcome is TurnOnWrongPassphrase ? BackupStrings.wrongPassphrase : null,
          action: 'Continue',
          onForgot: offerForgot ? () => forgot = true : null,
        );
        if (forgot) return Joined.forgot;
        if (passphrase == null) return Joined.stopped;
    }
    outcome = await turnOn(passphrase);
  }
}
