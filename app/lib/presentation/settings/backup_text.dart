// SPDX-License-Identifier: GPL-3.0-or-later
/// "Collections" for what the user made (albums, favorites, archive and hidden), and
/// "sync" only for keeping them the same on every device; "backup" only for photo details
/// and previews kept in Drive, and for a backup file.
library;

import '../../domain/models/library_status.dart';
import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';

/// [stage] must be one of sync's ([Stage.isSync]).
String syncWorkText(AppLocalizations l10n, Stage stage, int? left) {
  if (!stage.isSync) throw ArgumentError.value(stage, 'stage', 'not sync\'s');
  final what = l10n.syncWork(stage.name);
  return left != null ? l10n.syncWorkLeft(what, left) : what;
}

String stageWaitText(AppLocalizations l10n, StageWait w) => l10n.syncStageWait(w.name);

String syncProblemText(AppLocalizations l10n, SyncProblem p, [String? device]) => switch (p) {
  SyncProblem.needsUpdate => device == null ? l10n.syncProblemNeedsUpdateUnnamed : l10n.syncProblemNeedsUpdate(device),
  SyncProblem.rollback => device == null ? l10n.syncProblemRollbackUnnamed : l10n.syncProblemRollback(device),
  SyncProblem.libraryDeleted =>
    device == null ? l10n.syncProblemLibraryDeletedUnnamed : l10n.syncProblemLibraryDeleted(device),
  _ => l10n.syncProblem(p.name),
};
