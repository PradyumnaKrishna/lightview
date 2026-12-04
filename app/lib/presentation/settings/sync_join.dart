// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/dialogs.dart';
import 'backup_text.dart';
import 'passphrase_flow.dart';

enum Joined {
  on,

  /// Cancelled, or failed and the user was told why: nothing changed.
  stopped,

  forgot,
}

/// A failure is told here before [Joined.stopped] returns.
///
/// Each try comes right after the credential ([unlockedToKeep]): the engine reads this
/// phone's recovery key, or keeps the one typed, only shortly after an unlock. A failed
/// credential stops, as cancelling does.
Future<Joined> joinSync(BuildContext context, WidgetRef ref, {bool offerForgot = true}) async {
  // Read once: the page may go while a dialog is open.
  final sync = ref.read(syncClientProvider);
  final backup = ref.read(backupClientProvider);
  final device = ref.read(deviceClientProvider);
  final l10n = context.l10n;
  Future<TurnOn> turnOn([String? passphrase]) async => await unlockedToKeep(device, l10n.syncUnlockReason)
      ? sync.turnOn(passphrase: passphrase)
      : const TurnOnCancelled();
  var outcome = await turnOn();
  var made = false;
  while (true) {
    // Joined holds with the page gone too: what the user chose with it still applies.
    if (!context.mounted) return outcome is TurnedOn ? Joined.on : Joined.stopped;
    String? passphrase;
    switch (outcome) {
      case TurnedOn():
        return Joined.on;
      case TurnOnCancelled():
        return Joined.stopped;
      case TurnOnRefused(:final refusal):
        await tell(
          context,
          title: l10n.syncCouldntTurnOn,
          message: switch (refusal) {
            TurnOnRefusal.newerApp => l10n.syncRefusedNewerApp,
            TurnOnRefusal.damaged => l10n.syncRefusedDamaged,
          },
        );
        return Joined.stopped;
      case TurnOnFailed(:final problem):
        await tell(context, title: l10n.syncCouldntTurnOn, message: syncProblemText(l10n, problem));
        return Joined.stopped;
      // Asked again after a passphrase was made would loop; the engine is not expected to.
      case TurnOnNeedsPassphrase(libraryExists: false) when made:
        await tell(context, title: l10n.syncCouldntTurnOn, message: syncProblemText(l10n, SyncProblem.unknown));
        return Joined.stopped;
      case TurnOnNeedsPassphrase(libraryExists: false):
        if (!await makePassphrase(context, device: device, backup: backup)) return Joined.stopped;
        made = true;
      case TurnOnNeedsPassphrase() || TurnOnWrongPassphrase():
        var forgot = false;
        passphrase = await askPassphrase(
          context,
          device: device,
          message: l10n.syncFindKey,
          error: outcome is TurnOnWrongPassphrase ? l10n.backupKeyIncorrect : null,
          action: l10n.commonContinue,
          onForgot: offerForgot ? () => forgot = true : null,
        );
        if (forgot) return Joined.forgot;
        if (passphrase == null) return Joined.stopped;
    }
    outcome = await turnOn(passphrase);
  }
}
