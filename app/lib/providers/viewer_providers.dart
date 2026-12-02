// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/opened.dart';
import '../domain/models/people.dart';
import '../domain/models/viewer_item.dart';
import 'engine_providers.dart';
import 'keep_for.dart';
import 'people_providers.dart';

/// How long an item outlives its viewer page, so swiping back to it is instant.
const viewerItemKeep = Duration(seconds: 30);

/// Item [id] as its viewer page shows it ([ViewerItem]): the photo, its details and faces from
/// one engine call, so they show together. It opens without downloading, as the viewer does for
/// the photos either side of the one shown; [ViewerItemOpener.fetch] downloads a preview not
/// kept yet once its page is shown. As People changes, its details and faces are read again
/// and the photo stays: People sends a change made here at once, after it is written.
final viewerItemProvider = AsyncNotifierProvider.autoDispose.family<ViewerItemOpener, ViewerItem, String>(
  ViewerItemOpener.new,
);

/// Hidden people are left out; null while People is off or the item opens.
final itemFacesProvider = Provider.autoDispose.family<List<FaceInItem>?, String>(
  (ref, id) => ref.watch(viewerItemProvider(id).select((item) => item.value?.faces)),
);

class ViewerItemOpener extends AsyncNotifier<ViewerItem> {
  ViewerItemOpener(this.id);

  final String id;
  bool _fetching = false;

  /// Counts reads again: an answer is shown only while no newer read was asked.
  int _reads = 0;

  /// The named faces' pictures, asked for with the item.
  final _faceImages = <ProviderSubscription<Object?>>[];

  @override
  Future<ViewerItem> build() async {
    ref
      ..keepFor(viewerItemKeep)
      ..onDispose(_forgetFaces)
      ..listen(peopleProvider, (before, now) {
        if (before?.value != null && now.hasValue) unawaited(readAgain());
      });
    final item = await ref.watch(viewerClientProvider).open(id, fetch: false);
    _readyFaces(item);
    return item;
  }

  /// Downloads the photo's preview when none is kept: the user's read, asked for by the page shown.
  Future<void> fetch() async {
    if (_fetching || state.value?.opened is! NotKept) return;
    _fetching = true;
    try {
      final item = await ref.read(viewerClientProvider).open(id);
      if (ref.mounted) state = AsyncData(item);
    } catch (error, stack) {
      if (ref.mounted) state = AsyncError(error, stack);
    } finally {
      _fetching = false;
    }
  }

  /// The photo shown stays. A read that fails keeps what is shown: the next change reads again.
  Future<void> readAgain() async {
    final read = ++_reads;
    final ViewerItem again;
    try {
      again = await ref.read(viewerClientProvider).open(id, fetch: false);
    } on Exception {
      return;
    }
    final now = state.value;
    if (!ref.mounted || read != _reads || now == null) return;
    _readyFaces(again);
    state = AsyncData((
      opened: now.opened is NotKept ? again.opened : now.opened,
      details: again.details,
      faces: again.faces,
    ));
  }

  /// Asks for named faces' pictures now, so the details sheet shows them at once.
  void _readyFaces(ViewerItem item) {
    _forgetFaces();
    for (final f in item.faces ?? const <FaceInItem>[]) {
      if (f.name != null) _faceImages.add(ref.listen(faceImageProvider(f.face), (_, _) {}));
    }
  }

  void _forgetFaces() {
    for (final s in _faceImages) {
      s.close();
    }
    _faceImages.clear();
  }
}

/// Reads item [itemId]'s details and faces again now, while its viewer page is open: a change
/// asked from its Faces sheet shows without waiting for the people stream, which reads all of
/// People (about 100 ms on the emulator's 529 people).
void readFacesAgain(ProviderContainer container, String itemId) {
  if (container.exists(viewerItemProvider(itemId))) {
    unawaited(container.read(viewerItemProvider(itemId).notifier).readAgain());
  }
}

/// The sheet and the photo are different subtrees of the viewer, so it can't be widget state.
final selectedFaceProvider = NotifierProvider.autoDispose<SelectedFace, Face?>(SelectedFace.new);

class SelectedFace extends Notifier<Face?> {
  @override
  Face? build() => null;

  void select(Face face) => state = face;

  void clear() => state = null;
}

/// As the item's faces list it now, so a name given to it shows; null when none is selected there.
final selectedFaceInItemProvider = Provider.autoDispose.family<FaceInItem?, String>((ref, itemId) {
  final key = ref.watch(selectedFaceProvider.select((f) => f?.itemId == itemId ? f?.key : null));
  if (key == null) return null;
  return ref.watch(itemFacesProvider(itemId))?.where((f) => f.face.key == key).firstOrNull;
});
