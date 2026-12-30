// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/library_index.dart';
import '../domain/models/library_day.dart';
import '../domain/models/media_item.dart';
import '../domain/models/scope.dart';
import '../domain/models/search_query.dart';
import '../domain/models/selection_summary.dart';
import 'engine_providers.dart';

/// By ID, which survives the layout changing. Gone with its grid, except the timeline's, which
/// the shell watches too.
final selectionProvider = NotifierProvider.autoDispose.family<Selection, Set<String>, Scope>(Selection.new);

class Selection extends Notifier<Set<String>> {
  Selection(this.scope);

  final Scope scope;

  /// The selection before the drag under way, which each move recomputes its range on top of.
  Set<String> _dragBase = const {};

  @override
  Set<String> build() {
    if (scope case RankedScope(:final snapshot)) {
      // Its slices find what left the list as they are read again; its days carry no marks.
      ref.listen(rankedListProvider.select((r) => r[snapshot]?.gone ?? const <String>{}), (_, gone) {
        if (state.any(gone.contains)) {
          state = state.difference(gone);
          _dragBase = _dragBase.difference(gone);
        }
      });
      return const {};
    }
    ref.listen(daysProvider(scope), (previous, next) {
      if ((previous?.value, next.value) case (final before?, final after?) when !identical(before, after)) {
        unawaited(_prune(before, after));
      }
    });
    return const {};
  }

  void toggle(String id) => state = state.contains(id) ? ({...state}..remove(id)) : {...state, id};

  void startDrag() => _dragBase = state;

  /// A drag recomputes its whole range each move, on top of what [startDrag] kept; an empty [ids]
  /// puts the selection back.
  void drag(Iterable<String> ids, {required bool select}) =>
      state = select ? {..._dragBase, ...ids} : ({..._dragBase}..removeAll(ids));

  void clear() => state = _dragBase = const {};

  /// An item archived or hidden elsewhere must not stay selected. Only loaded months that hold a
  /// selected item and whose days moved are read again.
  Future<void> _prune(List<LibraryDay> before, List<LibraryDay> after) async {
    if (state.isEmpty) return;
    final now = {for (final d in after) d.day: d.signature};
    final changed = <DayChunk>{
      for (final d in before)
        if (now[d.day] != d.signature)
          (from: DateTime.utc(d.day.year, d.day.month), until: DateTime.utc(d.day.year, d.day.month + 1)),
    };
    final library = ref.read(libraryClientProvider);
    final Future<List<MediaItem>> Function(DayChunk) read;
    switch (scope) {
      case final LibraryScope scope:
        read = (month) => library.itemsBetween(scope, month.from, month.until);
      case SearchScope(:final snapshot):
        final search = ref.read(searchClientProvider);
        final chosen = ref.read(searchedClausesProvider)[snapshot];
        if (chosen == null) return;
        read = (month) async =>
            library.itemsOf(await search.between(chosen, month.from, month.until), within: collectionsOf(chosen));
      case TrashScope():
        read = (_) => library.trashed();
      case RankedScope():
        return;
    }
    final gone = <String>{};
    for (final month in changed) {
      final chunk = chunkProvider((scope, month));
      if (!ref.exists(chunk)) continue;
      final were = {
        for (final items in ref.read(chunk).value?.values ?? const <List<MediaItem>>[])
          for (final item in items)
            if (state.contains(item.id)) item.id,
      };
      if (were.isEmpty) continue;
      final still = {for (final item in await read(month)) item.id};
      if (!ref.mounted) return;
      gone.addAll(were.difference(still));
    }
    if (gone.isEmpty) return;
    state = state.difference(gone);
    _dragBase = _dragBase.difference(gone);
  }
}

/// Asked once the selection is still for [summaryAfter]: a drag changes it every frame.
final selectionSummaryProvider = FutureProvider.autoDispose.family<SelectionSummary?, Scope>((ref, scope) async {
  final ids = ref.watch(selectionProvider(scope));
  if (ids.isEmpty) return null;
  final libraryClient = ref.watch(libraryClientProvider);
  await Future<void>.delayed(summaryAfter);
  if (!ref.mounted) return null;
  return libraryClient.summary(ids);
});

const summaryAfter = Duration(milliseconds: 150);
