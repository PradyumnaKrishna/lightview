// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/album.dart';
import '../../domain/models/export.dart';
import '../../domain/models/mark.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../library/albums_page.dart';

/// Undo reverses only the items whose mark moved; items without details yet stay as they were.
Future<void> markWithUndo(BuildContext context, WidgetRef ref, Set<String> ids, Mark mark, {required bool on}) async {
  final choices = ref.read(choicesClientProvider);
  final (:changed, :notReady) = await choices.setMark(ids, mark, on: on);
  if (!context.mounted) return;
  final l10n = context.l10n;
  if (notReady.length == ids.length) return showToast(context, l10n.choicesNotReady(notReady.length));
  showToast(
    context,
    _withNotReady(l10n, markedText(l10n, mark, on: on, count: ids.length - notReady.length), notReady.length),
    kind: ToastKind.success,
    action: changed.isEmpty ? null : (l10n.commonUndo, () => choices.setMark(changed, mark, on: !on)),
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

/// False when the user closed the sheet.
Future<bool> addToAlbum(BuildContext context, WidgetRef ref, Set<String> ids) async {
  final albums = await ref.read(albumsProvider.future);
  if (!context.mounted) return false;
  final picked = await showSheet<AlbumSummary?>(
    context,
    builder: (context) => ListView(
      shrinkWrap: true,
      children: [
        ListRow(
          icon: Icons.add,
          title: context.l10n.commonNewAlbum,
          onTap: () => Navigator.pop(context, const AlbumSummary(id: '', name: '', count: 0)),
        ),
        for (final a in albums)
          ListRow(
            icon: Icons.photo_album_outlined,
            title: a.name,
            subtitle: '${a.count}',
            onTap: () => Navigator.pop(context, a),
          ),
      ],
    ),
  );
  if (picked == null || !context.mounted) return false;
  final choices = ref.read(choicesClientProvider);
  var album = picked;
  // The first row stands for a new album: named now, then filled.
  if (album.id.isEmpty) {
    final name = await askAlbumName(context, title: context.l10n.commonNewAlbum, action: context.l10n.commonCreate);
    if (name == null) return false;
    final id = await choices.createAlbum(name);
    if (id == null) return false;
    album = AlbumSummary(id: id, name: name.trim(), count: 0);
  }
  final (:change, :notReady) = await choices.addToAlbum(album.id, ids);
  ref.invalidate(albumsProvider);
  if (!context.mounted) return true;
  final l10n = context.l10n;
  if (change != AlbumChange.done) {
    showToast(context, albumNotChangedText(l10n, change), kind: ToastKind.error);
  } else if (notReady.length == ids.length) {
    showToast(context, l10n.choicesNotReady(notReady.length));
  } else {
    showToast(
      context,
      _withNotReady(l10n, l10n.choicesAddedToAlbum(ids.length - notReady.length, album.name), notReady.length),
      kind: ToastKind.success,
    );
  }
  return true;
}

/// The viewer gets no toast as originals start downloading: its pill ([showsProgress])
/// already shows that download.
Future<void> shareItems(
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
  if (originals == null || !context.mounted) return;
  final viewer = ref.read(viewerClientProvider);
  final exporting = ref.read(exportingProvider.notifier);
  final sharing = viewer.share(ids, originals: originals);
  if (originals) {
    // Stays while the originals download: the share sheet can take a while to come.
    if (!showsProgress) _showExporting(context, ref, Export.share, ids.length, sharing);
    exporting.start(ids, Export.share);
  }
  final ExportOutcome outcome;
  try {
    outcome = await sharing;
  } finally {
    if (originals) exporting.end(ids);
  }
  // Done shows as the share sheet; only what didn't go needs saying.
  if (outcome.cancelled || outcome.notDone.isEmpty || !context.mounted) return;
  final l10n = context.l10n;
  final (count, reason) = _missed(l10n, outcome.notDone);
  showToast(context, l10n.choicesNotShared(count, reason), kind: outcome.done == 0 ? ToastKind.error : ToastKind.info);
}

Future<void> saveItems(BuildContext context, WidgetRef ref, Set<String> ids, {bool showsProgress = false}) async {
  final viewer = ref.read(viewerClientProvider);
  final exporting = ref.read(exportingProvider.notifier);
  final saving = viewer.save(ids);
  if (!showsProgress) _showExporting(context, ref, Export.save, ids.length, saving);
  exporting.start(ids, Export.save);
  final ExportOutcome outcome;
  try {
    outcome = await saving;
  } finally {
    exporting.end(ids);
  }
  // Stopped by the user: the toast already went with the tap.
  if (outcome.cancelled || !context.mounted) return;
  showToast(
    context,
    _savedText(context.l10n, outcome),
    kind: switch (outcome) {
      ExportOutcome(notDone: []) => ToastKind.success,
      ExportOutcome(done: 0) => ToastKind.error,
      _ => ToastKind.info,
    },
  );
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

void _showExporting(BuildContext context, WidgetRef ref, Export export, int count, Future<void> work) {
  final l10n = context.l10n;
  final viewer = ref.read(viewerClientProvider);
  final message = l10n.choicesPreparing(export.name, count);
  final line = ValueNotifier(message);
  final progress = viewer.exportProgress().listen((p) => line.value = _exportingText(l10n, p));
  work.whenComplete(progress.cancel).ignore();
  showToast(
    context,
    message,
    until: work,
    live: line,
    action: (l10n.choicesStop, () => unawaited(viewer.cancelExport())),
  );
}

String _exportingText(AppLocalizations l10n, ExportProgress p) {
  final action = p.saving ? Export.save.name : Export.share.name;
  final bytes = formatBytes(l10n, p.bytes);
  final total = formatBytes(l10n, p.totalBytes);
  return p.files > 1
      ? l10n.choicesExportingOf(action, p.file, p.files, bytes, total)
      : l10n.choicesExporting(action, bytes, total);
}

enum Export { share, save }

final exportingProvider = NotifierProvider<Exporting, Map<String, Export>>(Exporting.new);

class Exporting extends Notifier<Map<String, Export>> {
  @override
  Map<String, Export> build() => const {};

  void start(Set<String> ids, Export export) => state = {...state, for (final id in ids) id: export};

  void end(Set<String> ids) => state = {
    for (final MapEntry(:key, :value) in state.entries)
      if (!ids.contains(key)) key: value,
  };
}

Future<void> removeFromAlbum(BuildContext context, WidgetRef ref, String albumId, Set<String> ids) async {
  final choices = ref.read(choicesClientProvider);
  final change = await choices.removeFromAlbum(albumId, ids);
  ref.invalidate(albumsProvider);
  if (!context.mounted) return;
  final l10n = context.l10n;
  if (change != AlbumChange.done) {
    return showToast(context, albumNotChangedText(l10n, change), kind: ToastKind.error);
  }
  showToast(
    context,
    l10n.choicesRemovedFromAlbum(ids.length),
    action: (
      l10n.commonUndo,
      () async {
        await choices.addToAlbum(albumId, ids);
        ref.invalidate(albumsProvider);
      },
    ),
  );
}
