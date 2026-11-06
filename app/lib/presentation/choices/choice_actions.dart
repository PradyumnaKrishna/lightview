// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/album.dart';
import '../../domain/models/export.dart';
import '../../domain/models/mark.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../common_strings.dart';
import '../library/albums_page.dart';
import '../library/library_strings.dart';
import 'choice_strings.dart';

/// Undo reverses only the items whose mark moved; items without details yet stay as they were.
Future<void> markWithUndo(BuildContext context, WidgetRef ref, Set<String> ids, Mark mark, {required bool on}) async {
  final choices = ref.read(choicesClientProvider);
  final (:changed, :notReady) = await choices.setMark(ids, mark, on: on);
  if (!context.mounted) return;
  if (notReady.length == ids.length) return showToast(context, ChoiceStrings.notReady(notReady.length));
  showToast(
    context,
    ChoiceStrings.marked(mark, on: on, count: ids.length - notReady.length, notReady: notReady.length),
    kind: ToastKind.success,
    action: changed.isEmpty ? null : (CommonStrings.undo, () => choices.setMark(changed, mark, on: !on)),
  );
}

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
          title: LibraryStrings.newAlbum,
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
    final name = await askAlbumName(context, title: LibraryStrings.newAlbum, action: LibraryStrings.create);
    if (name == null) return false;
    final id = await choices.createAlbum(name);
    if (id == null) return false;
    album = AlbumSummary(id: id, name: name.trim(), count: 0);
  }
  final (:change, :notReady) = await choices.addToAlbum(album.id, ids);
  ref.invalidate(albumsProvider);
  if (!context.mounted) return true;
  if (change != AlbumChange.done) {
    showToast(context, LibraryStrings.albumNotChanged(change), kind: ToastKind.error);
  } else if (notReady.length == ids.length) {
    showToast(context, ChoiceStrings.notReady(notReady.length));
  } else {
    showToast(
      context,
      ChoiceStrings.added(album.name, count: ids.length - notReady.length, notReady: notReady.length),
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
          title: ids.length == 1 ? 'Share preview' : 'Share previews',
          subtitle: 'The copy on this phone, at once',
          onTap: () => Navigator.pop(context, false),
        ),
        ListRow(
          icon: Icons.cloud_download_outlined,
          title: ids.length == 1 ? 'Share original' : 'Share originals',
          subtitle: originalBytes == null
              ? 'Full quality, downloaded first'
              : 'Full quality, ${formatBytes(originalBytes)} downloaded first',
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
    if (!showsProgress) _showExporting(context, ref, ChoiceStrings.preparing(ids.length, save: false), sharing);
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
  showToast(context, ChoiceStrings.notShared(outcome), kind: outcome.done == 0 ? ToastKind.error : ToastKind.info);
}

Future<void> saveItems(BuildContext context, WidgetRef ref, Set<String> ids, {bool showsProgress = false}) async {
  final viewer = ref.read(viewerClientProvider);
  final exporting = ref.read(exportingProvider.notifier);
  final saving = viewer.save(ids);
  if (!showsProgress) _showExporting(context, ref, ChoiceStrings.preparing(ids.length, save: true), saving);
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
    ChoiceStrings.saved(outcome),
    kind: switch (outcome) {
      ExportOutcome(notDone: []) => ToastKind.success,
      ExportOutcome(done: 0) => ToastKind.error,
      _ => ToastKind.info,
    },
  );
}

/// Shows [message] until [work] ends, its line following the download as the engine
/// reports it ("Sharing 2 of 3 · 12 MB of 40 MB"), with Stop.
void _showExporting(BuildContext context, WidgetRef ref, String message, Future<void> work) {
  final viewer = ref.read(viewerClientProvider);
  final line = ValueNotifier(message);
  // Polled while the work runs: the engine has the counts, and they change many times a second.
  final poll = Timer.periodic(const Duration(milliseconds: 500), (_) async {
    if (await viewer.exportProgress() case final p?) line.value = ChoiceStrings.exporting(p);
  });
  work.whenComplete(poll.cancel).ignore();
  showToast(context, message, until: work, live: line, action: ('Stop', () => unawaited(viewer.cancelExport())));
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
  if (change != AlbumChange.done) {
    return showToast(context, LibraryStrings.albumNotChanged(change), kind: ToastKind.error);
  }
  showToast(
    context,
    ChoiceStrings.removed(ids.length),
    action: (
      CommonStrings.undo,
      () async {
        await choices.addToAlbum(albumId, ids);
        ref.invalidate(albumsProvider);
      },
    ),
  );
}
