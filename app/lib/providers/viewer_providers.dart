// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/library_index.dart';
import '../domain/models/mark.dart';
import '../domain/models/media_item.dart';
import '../domain/models/opened.dart';
import '../domain/models/people.dart';
import '../domain/models/scope.dart';
import '../domain/models/viewer_item.dart';
import 'choices_providers.dart';
import 'engine_providers.dart';
import 'keep_for.dart';
import 'people_providers.dart';

/// How long an item outlives its viewer page, so swiping back to it is instant.
const viewerItemKeep = Duration(seconds: 30);

/// The photo, details and faces come from one engine call, so they show together. It opens without
/// downloading; [ViewerItemOpener.fetch] downloads a missing preview once its page shows.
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

  final _faceWatches = <ProviderSubscription<Object?>>[];

  late void Function() _letGo;

  /// Its file moved: it is opened afresh once no page shows it.
  void moved() => _letGo();

  @override
  Future<ViewerItem> build() async {
    _letGo = ref.keepFor(viewerItemKeep);
    ref.onDispose(_forgetFaces);
    final item = await ref.watch(viewerClientProvider).open(id, fetch: false);
    if (!ref.mounted) return item;
    _readyFaces(item);
    return item;
  }

  Future<void> fetch() async {
    if (_fetching || state.value?.opened is! NotKept) return;
    _fetching = true;
    try {
      final item = await ref.read(viewerClientProvider).open(id);
      if (ref.mounted) {
        _readyFaces(item);
        state = AsyncData(item);
      }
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

  /// Asks for named faces' pictures now, so the details sheet shows them at once, and reads the item
  /// again when someone its faces show changes. Faces the user moves read it again themselves
  /// ([People.facesChanged]).
  void _readyFaces(ViewerItem item) {
    _forgetFaces();
    for (final f in item.faces ?? const <FaceInItem>[]) {
      if (f.name != null) _faceWatches.add(ref.listen(faceImageProvider(f.face), (_, _) {}));
      if (f.personId case final id?) {
        // From null, People has only just loaded.
        _faceWatches.add(
          ref.listen(personProvider(id).select((p) => p == null ? null : (p.id, p.name, p.hidden)), (before, _) {
            if (before != null) unawaited(readAgain());
          }),
        );
      }
    }
  }

  void _forgetFaces() {
    for (final s in _faceWatches) {
      s.close();
    }
    _faceWatches.clear();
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

/// As the item's faces list it now, so a name given to it shows.
final selectedFaceInItemProvider = Provider.autoDispose.family<FaceInItem?, String>((ref, itemId) {
  final key = ref.watch(selectedFaceProvider.select((f) => f?.itemId == itemId ? f?.key : null));
  if (key == null) return null;
  return ref.watch(itemFacesProvider(itemId))?.where((f) => f.face.key == key).firstOrNull;
});

/// The viewer's session providers are keyed by it, so a viewer opened over another keeps its own.
final class ViewerVisit {
  ViewerVisit({required this.id, required this.at, required this.scope, required this.onMarksFailed});

  final String id;
  final int at;
  final Scope? scope;

  final void Function() onMarksFailed;
}

/// The marks set in a viewer, by item and mark, applied once it closes: applied at once, an
/// item hidden, archived or unfavorited in Favorites would leave the list and the viewer
/// would jump. They are applied too when the app is hidden, as Android may end it there with
/// the viewer still open. One call per mark and direction; a mark set back to how it was
/// changes nothing, so applying again on close is harmless.
final viewerMarksProvider = NotifierProvider.autoDispose.family<ViewerMarks, Map<(String, Mark), bool>, ViewerVisit>(
  ViewerMarks.new,
);

class ViewerMarks extends Notifier<Map<(String, Mark), bool>> {
  ViewerMarks(this.visit);

  final ViewerVisit visit;
  late Marks _marks;

  /// What applying the marks on close changed, by mark and direction, so an Undo after
  /// close reverses exactly the items whose mark moved.
  final _applied = <(Mark, bool), Future<Set<String>>>{};

  var _set = <(String, Mark), bool>{};

  @override
  Map<(String, Mark), bool> build() {
    _marks = ref.read(marksProvider.notifier);
    final hidden = AppLifecycleListener(onHide: _apply);
    ref.onDispose(() {
      hidden.dispose();
      _apply();
    });
    return _set;
  }

  void mark(String id, Mark mark, {required bool on}) => state = _set = {..._set, (id, mark): on};

  /// Takes back [mark] set [on] on item [id]: here while the viewer is open; once it closed,
  /// in the engine, and only if applying it moved the mark.
  Future<void> undo(String id, Mark mark, {required bool on}) async {
    if (ref.mounted) return this.mark(id, mark, on: !on);
    final changed = await _applied[(mark, on)];
    if (changed != null && changed.contains(id)) await _marks.set({id}, mark, on: !on);
  }

  void _apply() {
    final byChange = <(Mark, bool), Set<String>>{};
    for (final MapEntry(key: (id, mark), value: on) in _set.entries) {
      byChange.putIfAbsent((mark, on), () => {}).add(id);
    }
    for (final MapEntry(key: (mark, on), value: ids) in byChange.entries) {
      final before = _applied[(mark, on)] ?? Future.value(<String>{});
      final now = _marks
          .set(ids, mark, on: on)
          .then(
            (r) => r.changed,
            onError: (Object _) {
              visit.onMarksFailed();
              return <String>{};
            },
          );
      _applied[(mark, on)] = Future.wait([before, now]).then((both) => {...both[0], ...both[1]});
    }
  }
}

/// Item [number] of [index] in [scope], as first read once its month loaded. A list the
/// viewer holds while it moves to the shown item's new place keeps showing what it showed,
/// though its months have loaded again since.
final listedItemProvider = NotifierProvider.autoDispose.family<ListedItem, MediaItem?, (Scope, LibraryIndex, int)>(
  ListedItem.new,
);

class ListedItem extends Notifier<MediaItem?> {
  ListedItem(this.at);

  final (Scope, LibraryIndex, int) at;

  @override
  MediaItem? build() {
    final (scope, index, number) = at;
    if (!index.contains(number)) return null;
    final (day, within) = index.locate(number);
    final chunk = chunkProvider((scope, index.chunks[index.chunkOfDay[day]]));
    MediaItem? pick(Map<DateTime, List<MediaItem>>? byDay) {
      final items = byDay?[index.days[day].day];
      return items != null && within < items.length ? items[within] : null;
    }

    if (pick(ref.read(chunk).value) case final item?) return item;
    late final ProviderSubscription<AsyncValue<Map<DateTime, List<MediaItem>>>> loading;
    loading = ref.listen(chunk, (_, now) {
      if (pick(now.value) case final item?) {
        loading.close();
        state = item;
      }
    });
    return null;
  }
}

/// Nowhere while [loading]: the months it could be in are still loading.
typedef ItemPlace = ({int? number, bool loading});

final itemPlaceProvider = Provider.autoDispose
    .family<ItemPlace, ({Scope scope, LibraryIndex index, String id, DateTime? takenAt, int near})>((ref, key) {
      final (:scope, :index, :id, :takenAt, :near) = key;
      if (index.contains(near) && ref.watch(listedItemProvider((scope, index, near)))?.id == id) {
        return (number: near, loading: false);
      }
      // Its place follows from the list itself, without reading its slices.
      if (scope is RankedScope) {
        final ranked = rankedSnapshot(ref, scope);
        if (ranked == null || ranked.gone.contains(id)) return (number: null, loading: false);
        final at = ranked.ids.indexOf(id);
        if (at < 0) return (number: null, loading: false);
        return (number: at - ranked.ids.take(at).where(ranked.gone.contains).length, loading: false);
      }
      final chunks = {
        if (index.contains(near)) index.chunkOf(near),
        if (takenAt != null) ...index.chunks.where((c) => !takenAt.isBefore(c.from) && takenAt.isBefore(c.until)),
      };
      var loading = false;
      for (final chunk in chunks) {
        final byDay = ref.watch(chunkProvider((scope, chunk))).value;
        if (byDay == null) {
          loading = true;
          continue;
        }
        for (final MapEntry(key: day, value: items) in byDay.entries) {
          final within = items.indexWhere((i) => i.id == id);
          final dayIndex = index.days.indexWhere((d) => d.day == day);
          if (within >= 0 && dayIndex >= 0) return (number: index.startOf(dayIndex) + within, loading: false);
        }
      }
      return (number: null, loading: loading);
    });

typedef ViewerListing = ({LibraryIndex? index, int at, String? shownId, DateTime? shownAt});

/// A viewer's list, following the item shown: when the list changes, the viewer moves to
/// where the new one has it, and keeps the list it has until it knows where that is (while
/// the months it may be in load). A person's list, which loads again after each change to
/// People, is held while it does.
final viewerListingProvider = NotifierProvider.autoDispose.family<ViewerList, ViewerListing, ViewerVisit>(
  ViewerList.new,
);

class ViewerList extends Notifier<ViewerListing> {
  ViewerList(this.visit);

  final ViewerVisit visit;

  LibraryIndex? _latest;

  (Scope, LibraryIndex, int)? _shownKey;
  ProviderSubscription<MediaItem?>? _shown;
  ({Scope scope, LibraryIndex index, String id, DateTime? takenAt, int near})? _placeKey;
  ProviderSubscription<ItemPlace>? _place;

  Scope get _scope => visit.scope!;

  @override
  ViewerListing build() {
    _latest = ref
        .listen(libraryIndexProvider(_scope), (_, listed) {
          if (_scope is PersonScope && listed.isLoading) return;
          if (listed.value case final index? when !identical(index, _latest)) {
            _latest = index;
            _update();
          }
        })
        .read()
        .value;
    return _settle((index: null, at: visit.at, shownId: visit.id, shownAt: null));
  }

  void paged(int number) => state = _settle((index: state.index, at: number, shownId: null, shownAt: null));

  void _update() {
    if (ref.mounted) state = _settle(state);
  }

  ViewerListing _settle(ViewerListing now) {
    var s = now;
    // Each step reads an item or moves to the latest list, so few are ever taken.
    for (var step = 0; step < 8; step++) {
      _listen(s);
      final next = _next(s);
      if (next == s) break;
      s = next;
    }
    return s;
  }

  ViewerListing _next(ViewerListing s) {
    if (_shown?.read() case final item?
        when (s.shownId ?? item.id) == item.id && (s.shownId != item.id || s.shownAt != item.capturedAt)) {
      return (index: s.index, at: s.at, shownId: item.id, shownAt: item.capturedAt);
    }
    final latest = _latest;
    if (latest == null) return s;
    final place = s.shownId == null ? null : _place?.read();
    if (place?.number case final number? when number != s.at) {
      return (index: latest, at: number, shownId: s.shownId, shownAt: s.shownAt);
    }
    // Until it is known where the new list has the item, the list stays as it was: the new
    // one may have nothing, or another item, where the viewer is.
    if (identical(latest, s.index) || (place != null && place.loading && s.index != null)) return s;
    return (index: latest, at: s.at, shownId: s.shownId, shownAt: s.shownAt);
  }

  void _listen(ViewerListing s) {
    final index = s.index;
    final shownKey = index == null ? null : (_scope, index, s.at);
    if (shownKey != _shownKey) {
      _shown?.close();
      _shownKey = shownKey;
      _shown = shownKey == null ? null : ref.listen(listedItemProvider(shownKey), (_, _) => _update());
    }
    final (latest, id) = (_latest, s.shownId);
    final placeKey = latest == null || id == null
        ? null
        : (scope: _scope, index: latest, id: id, takenAt: s.shownAt, near: s.at);
    if (placeKey != _placeKey) {
      _place?.close();
      _placeKey = placeKey;
      _place = placeKey == null ? null : ref.listen(itemPlaceProvider(placeKey), (_, _) => _update());
    }
  }
}
