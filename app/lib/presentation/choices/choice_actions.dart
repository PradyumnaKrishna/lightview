// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/export.dart';
import '../../domain/models/mark.dart';
import '../../domain/models/trash_move.dart';
import '../../l10n/l10n.dart';
import '../../providers/choices_providers.dart';
import '../../providers/engine_providers.dart';
import '../../providers/viewer_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

/// Undo reverses only the items whose mark moved; items without details yet stay as they were.
Future<void> markWithUndo(BuildContext context, WidgetRef ref, Set<String> ids, Mark mark, {required bool on}) async {
  final marks = ref.read(marksProvider.notifier);
  final (:changed, :notReady) = await marks.set(ids, mark, on: on);
  if (!context.mounted) return;
  final l10n = context.l10n;
  if (notReady.length == ids.length) return showToast(context, l10n.choicesNotReady(notReady.length));
  showToast(
    context,
    _withNotReady(l10n, markedText(l10n, mark, on: on, count: ids.length - notReady.length), notReady.length),
    kind: ToastKind.success,
    action: changed.isEmpty ? null : (l10n.commonUndo, () => marks.set(changed, mark, on: !on)),
  );
}

String markedText(AppLocalizations l10n, Mark mark, {required bool on, required int count}) => switch ((mark, on)) {
  (Mark.favorite, true) => l10n.choicesAddedToFavorites(count),
  (Mark.favorite, false) => l10n.choicesRemovedFromFavorites(count),
  (Mark.archived, true) => l10n.choicesArchived(count),
  (Mark.archived, false) => l10n.choicesUnarchived(count),
  (Mark.hidden, true) => l10n.choicesMovedToHidden(count),
  (Mark.hidden, false) => l10n.choicesRemovedFromHidden(count),
};

String _withNotReady(AppLocalizations l10n, String done, int notReady) =>
    notReady == 0 ? done : l10n.choicesDoneNotReady(done, notReady);

/// Android asks first, every time; a no changes nothing. Only the phone's own among [ids] move, and only what is in
/// the trash is deleted. Returns how many moved.
Future<int> moveToTrash(
  BuildContext context,
  WidgetRef ref,
  Set<String> ids, {
  TrashMove move = TrashMove.toTrash,
}) async {
  final l10n = context.l10n;
  final moved = await _move(ref, ids, move);
  if (moved > 0 && context.mounted) {
    showToast(context, switch (move) {
      TrashMove.toTrash => l10n.trashMoved(moved),
      TrashMove.restore => l10n.trashRestored(moved),
      TrashMove.delete => l10n.trashDeleted(moved),
    }, kind: ToastKind.success);
  }
  return moved;
}

Future<int> _move(WidgetRef ref, Set<String> ids, TrashMove move) async {
  final container = ProviderScope.containerOf(ref.context, listen: false);
  final moved = await container.read(libraryClientProvider).moveToTrash(ids, move);
  for (final item in ids.map(viewerItemProvider.call)) {
    if (container.exists(item)) container.read(item.notifier).moved();
  }
  return moved;
}

/// For a selection mixing the phone's own with Drive's: says what happens to each, then archives
/// Drive's and asks Android to trash the phone's. Archiving goes first, while the catalog still
/// tells the two apart. Undo is offered only when nothing went to the trash: it could bring back
/// only what was archived. False when the user cancelled before anything changed.
Future<bool> trashAndArchive(BuildContext context, WidgetRef ref, Set<String> ids, {required int onPhone}) async {
  final l10n = context.l10n;
  final fromDrive = ids.length - onPhone;
  final text = Theme.of(context).textTheme.bodyMedium;
  Widget line(IconData icon, String label) => Padding(
    padding: const EdgeInsets.symmetric(vertical: Space.xs),
    child: Row(
      children: [
        Icon(icon, size: IconSizes.regular, color: context.palette.muted),
        const SizedBox(width: Space.m),
        Expanded(child: Text(label, style: text)),
      ],
    ),
  );
  final yes = await confirm(
    context,
    title: l10n.timelineRemoveTitle(ids.length),
    content: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        line(Icons.smartphone_outlined, l10n.timelineRemoveOnPhone(onPhone)),
        line(Icons.archive_outlined, l10n.timelineRemoveFromDrive(fromDrive)),
      ],
    ),
    action: l10n.timelineSelectionRemove,
  );
  if (!yes) return false;
  final marks = ref.read(marksProvider.notifier);
  final (:changed, :notReady) = await marks.set(ids, Mark.archived, on: true);
  final trashed = await _move(ref, ids, TrashMove.toTrash);
  if (!context.mounted) return true;
  final archived = fromDrive - notReady.length;
  if (trashed == 0 && archived == 0) {
    showToast(context, l10n.choicesNotReady(notReady.length));
    return false;
  }
  final done = trashed == 0
      ? markedText(l10n, Mark.archived, on: true, count: archived)
      : l10n.choicesTrashedAndArchived(trashed, archived);
  showToast(
    context,
    _withNotReady(l10n, done, notReady.length),
    kind: ToastKind.success,
    action: changed.isEmpty || trashed > 0
        ? null
        : (l10n.commonUndo, () => marks.set(changed, Mark.archived, on: false)),
  );
  return true;
}

/// False when the user cancelled: dismissed the choice of previews or originals, or stopped it.
/// The viewer gets no toast as originals download: its pill ([showsProgress]) shows it.
Future<bool> shareItems(
  BuildContext context,
  WidgetRef ref,
  Set<String> ids, {
  bool? originals,
  int? originalBytes,
  bool showsProgress = false,
}) async {
  originals ??= await showSheet<bool>(
    context,
    builder: (context) => Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        ListRow(
          icon: Icons.image_outlined,
          title: context.l10n.choicesSharePreviews(ids.length),
          subtitle: context.l10n.choicesSharePreviewsDetail,
          onTap: () => Navigator.pop(context, false),
        ),
        ListRow(
          icon: Icons.cloud_download_outlined,
          title: context.l10n.choicesShareOriginals(ids.length),
          subtitle: originalBytes == null
              ? context.l10n.choicesShareOriginalsDetail
              : context.l10n.choicesShareOriginalsDetailSize(formatBytes(context.l10n, originalBytes)),
          onTap: () => Navigator.pop(context, true),
        ),
      ],
    ),
  );
  if (originals == null || !context.mounted) return false;
  final exporting = ref.read(exportingProvider.notifier);
  final sharing = exporting.share(ids, originals: originals);
  // Stays while the originals download: the share sheet can take a while to come.
  if (originals && !showsProgress) _showExporting(context, exporting, Export.share, ids.length, sharing);
  final outcome = await sharing;
  if (outcome.cancelled) return false;
  if (outcome.notDone.isEmpty || !context.mounted) return true;
  final l10n = context.l10n;
  final (count, reason) = _missed(l10n, outcome.notDone);
  showToast(context, l10n.choicesNotShared(count, reason), kind: outcome.done == 0 ? ToastKind.error : ToastKind.info);
  return true;
}

/// False when the user stopped it.
Future<bool> saveItems(BuildContext context, WidgetRef ref, Set<String> ids, {bool showsProgress = false}) async {
  final exporting = ref.read(exportingProvider.notifier);
  final saving = exporting.save(ids);
  if (!showsProgress) _showExporting(context, exporting, Export.save, ids.length, saving);
  final outcome = await saving;
  if (outcome.cancelled) return false;
  if (!context.mounted) return true;
  showToast(
    context,
    _savedText(context.l10n, outcome),
    kind: switch (outcome) {
      ExportOutcome(notDone: []) => ToastKind.success,
      ExportOutcome(done: 0) => ToastKind.error,
      _ => ToastKind.info,
    },
  );
  return true;
}

String _savedText(AppLocalizations l10n, ExportOutcome outcome) {
  final saved = l10n.choicesSaved(outcome.done);
  if (outcome.notDone.isEmpty) return saved;
  final (count, reason) = _missed(l10n, outcome.notDone);
  return outcome.done == 0 ? l10n.choicesNotSaved(count, reason) : l10n.choicesSavedSome(saved, count, reason);
}

(int, String) _missed(AppLocalizations l10n, List<NotExported> reasons) {
  final counts = <NotExported, int>{};
  for (final r in reasons) {
    counts[r] = (counts[r] ?? 0) + 1;
  }
  final reason = (counts.entries.toList()..sort((a, b) => b.value.compareTo(a.value))).first.key;
  return (reasons.length, l10n.choicesNotExportedReason(reason.name));
}

void _showExporting(BuildContext context, Exporting exporting, Export export, int count, Future<void> work) {
  final l10n = context.l10n;
  final message = l10n.choicesPreparing(export.name, count);
  final line = ValueNotifier(message);
  final progress = exporting.progress().listen((p) => line.value = _exportingText(l10n, p));
  work.whenComplete(progress.cancel).ignore();
  showToast(context, message, until: work, live: line, action: (l10n.choicesStop, () => unawaited(exporting.cancel())));
}

String _exportingText(AppLocalizations l10n, ExportProgress p) {
  final action = p.saving ? Export.save.name : Export.share.name;
  final bytes = formatBytes(l10n, p.bytes);
  final total = formatBytes(l10n, p.totalBytes);
  return p.files > 1
      ? l10n.choicesExportingOf(action, p.file, p.files, bytes, total)
      : l10n.choicesExporting(action, bytes, total);
}
