// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/album.dart';
import '../../domain/models/mark.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../common_strings.dart';
import '../library/albums_page.dart';
import '../library/library_strings.dart';
import 'choice_strings.dart';

/// Undo reverses only the items whose mark moved; items without details yet stay as they were.
Future<void> markWithUndo(BuildContext context, WidgetRef ref, Set<String> ids, Mark mark, {required bool on}) async {
  final choices = ref.read(choicesClientProvider);
  final (:changed, :notReady) = await choices.setMark(ids, mark, on: on);
  if (!context.mounted) return;
  if (changed.isEmpty && notReady.isNotEmpty) {
    return showToast(context, ChoiceStrings.notReady(notReady.length), kind: ToastKind.error);
  }
  showToast(
    context,
    ChoiceStrings.marked(mark, on: on, count: ids.length - notReady.length, notReady: notReady.length),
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
  showToast(
    context,
    change == AlbumChange.done
        ? ChoiceStrings.added(album.name, count: ids.length - notReady.length, notReady: notReady.length)
        : LibraryStrings.albumNotChanged(change),
    kind: change == AlbumChange.done ? ToastKind.info : ToastKind.error,
  );
  return true;
}

/// Asks whether to share the previews already on the phone (at once) or the originals
/// (downloaded first), unless [originals] says, then opens the share sheet; says what
/// couldn't go.
Future<void> shareItems(BuildContext context, WidgetRef ref, Set<String> ids, {bool? originals}) async {
  originals ??= await showSheet<bool>(
    context,
    builder: (context) => Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        ListRow(
          icon: Icons.image_outlined,
          title: ChoiceStrings.sharePreview,
          subtitle: ChoiceStrings.sharePreviewDetail,
          onTap: () => Navigator.pop(context, false),
        ),
        ListRow(
          icon: Icons.cloud_download_outlined,
          title: ChoiceStrings.shareOriginal,
          subtitle: ChoiceStrings.shareOriginalDetail,
          onTap: () => Navigator.pop(context, true),
        ),
      ],
    ),
  );
  if (originals == null || !context.mounted) return;
  final (:done, :notDone) = await ref.read(viewerClientProvider).share(ids, originals: originals);
  if (notDone > 0 && context.mounted) {
    showToast(context, ChoiceStrings.notShared(notDone, previews: !originals), kind: ToastKind.error);
  }
}

/// Saves the originals to Downloads/Light View and says how many went.
Future<void> saveItems(BuildContext context, WidgetRef ref, Set<String> ids) async {
  final (:done, :notDone) = await ref.read(viewerClientProvider).save(ids);
  if (!context.mounted) return;
  showToast(context, ChoiceStrings.saved(done, notDone), kind: done == 0 ? ToastKind.error : ToastKind.info);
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
