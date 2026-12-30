// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;

import '../domain/library_index.dart';
import '../domain/models/activity.dart';
import '../domain/models/export.dart';
import '../domain/models/library_day.dart';
import '../domain/models/library_status.dart';
import '../domain/models/media_item.dart';
import '../domain/models/opened.dart';
import '../domain/models/photo_search.dart';
import '../domain/models/scope.dart';
import '../domain/models/search_query.dart';
import '../infrastructure/engine/clients.dart';
import '../infrastructure/engine/fake_engine.dart';
import '../infrastructure/engine/pigeon_backup.dart';
import '../infrastructure/engine/pigeon_choices.dart';
import '../infrastructure/engine/pigeon_device.dart';
import '../infrastructure/engine/pigeon_health.dart';
import '../infrastructure/engine/pigeon_library.dart';
import '../infrastructure/engine/pigeon_people.dart';
import '../infrastructure/engine/pigeon_search.dart';
import '../infrastructure/engine/pigeon_settings.dart';
import '../infrastructure/engine/pigeon_smart_features.dart';
import '../infrastructure/engine/pigeon_sources.dart';
import '../infrastructure/engine/pigeon_sync.dart';
import '../infrastructure/engine/pigeon_viewer.dart';
import '../ui/first_frame.dart';
import 'keep_for.dart';
import 'people_providers.dart';

final libraryClientProvider = Provider<LibraryClient>((ref) => PigeonLibrary());
final searchClientProvider = Provider<SearchClient>((ref) => PigeonSearch());
final viewerClientProvider = Provider<ViewerClient>((ref) => PigeonViewer());
final choicesClientProvider = Provider<ChoicesClient>((ref) => PigeonChoices());
final settingsClientProvider = Provider<SettingsClient>((ref) => PigeonSettings());
final sourcesClientProvider = Provider<SourcesClient>((ref) => PigeonSources());
final healthClientProvider = Provider<HealthClient>((ref) => PigeonHealth());
final deviceClientProvider = Provider<DeviceClient>((ref) => PigeonDevice());
final backupClientProvider = Provider<BackupClient>((ref) => PigeonBackup());
final syncClientProvider = Provider<SyncClient>((ref) => PigeonSync());
final smartFeaturesClientProvider = Provider<SmartFeaturesClient>((ref) => PigeonSmartFeatures());
final peopleClientProvider = Provider<PeopleClient>((ref) => PigeonPeople());

List<Override> fakeEngineOverrides(FakeEngine engine) => [
  libraryClientProvider.overrideWithValue(engine),
  searchClientProvider.overrideWithValue(engine.search),
  viewerClientProvider.overrideWithValue(engine),
  choicesClientProvider.overrideWithValue(engine),
  settingsClientProvider.overrideWithValue(engine),
  sourcesClientProvider.overrideWithValue(engine),
  healthClientProvider.overrideWithValue(engine),
  deviceClientProvider.overrideWithValue(engine),
  backupClientProvider.overrideWithValue(engine),
  syncClientProvider.overrideWithValue(engine),
  smartFeaturesClientProvider.overrideWithValue(engine.smartFeatures),
  peopleClientProvider.overrideWithValue(engine.people),
];

/// The clauses of each search's latest search by date, by snapshot, kept until its next: its grid
/// and the viewer read them. A search opened over another keeps its own, leaving the other's.
final searchedClausesProvider = NotifierProvider<SearchedClauses, Map<int, List<Clause>>>(SearchedClauses.new);

class SearchedClauses extends Notifier<Map<int, List<Clause>>> {
  var _last = 0;
  final _owners = <Ref, int>{};

  @override
  Map<int, List<Clause>> build() => const {};

  /// Replaces [owner]'s last, unless it holds the same clauses: its scope, loaded already, stays.
  /// Those of searches closed since go too.
  Scope keep(Ref owner, List<Clause> chosen) {
    if (_owners[owner] case final last? when listEquals(state[last], chosen)) return SearchScope(last);
    final snapshot = ++_last;
    _owners
      ..removeWhere((o, _) => !o.mounted)
      ..[owner] = snapshot;
    state = {for (final s in _owners.values) s: state[s] ?? chosen};
    return SearchScope(snapshot);
  }
}

/// The clauses [scope] names, while its search keeps them.
List<Clause>? _searched(Ref ref, SearchScope scope) =>
    ref.watch(searchedClausesProvider.select((s) => s[scope.snapshot]));

/// [gone] were found hidden or deleted since the search, and leave the list for good.
/// [starts] are where its slices begin, a section always at one, and [sections] the slices that begin
/// a section; [within] is where the search looked besides everything shown.
typedef RankedSnapshot = ({
  int snapshot,
  List<String> ids,
  Set<String> gone,
  List<int> starts,
  Map<int, SectionKind> sections,
  Set<SearchCollection> within,
});

/// Each search's latest results, by snapshot, item IDs in their order, kept until its next: the
/// grid and the viewer index into them. A search opened over another keeps its own, leaving the
/// other's.
final rankedListProvider = NotifierProvider<RankedList, Map<int, RankedSnapshot>>(RankedList.new);

class RankedList extends Notifier<Map<int, RankedSnapshot>> {
  var _last = 0;
  final _owners = <Ref, int>{};

  @override
  Map<int, RankedSnapshot> build() => const {};

  /// Replaces [owner]'s last, and those of searches closed since; a new scope each time, so a new
  /// search starts at its top. [sections] are where tiers after the first begin.
  Scope keep(
    Ref owner,
    List<String> ids, {
    List<Section> sections = const [],
    Set<SearchCollection> within = const {},
  }) {
    final snapshot = ++_last;
    final cuts = {for (final s in sections) s.start: s.kind};
    final starts = <int>[];
    final sectionOf = <int, SectionKind>{};
    for (var i = 0; i < ids.length;) {
      if (cuts[i] case final kind?) sectionOf[starts.length] = kind;
      starts.add(i);
      final nextCut = cuts.keys.where((c) => c > i).fold(ids.length, min);
      i = min(i + rankedSlice, nextCut);
    }
    _owners
      ..removeWhere((o, _) => !o.mounted)
      ..[owner] = snapshot;
    state = {
      for (final s in _owners.values)
        s:
            state[s] ??
            (snapshot: snapshot, ids: ids, gone: const {}, starts: starts, sections: sectionOf, within: within),
    };
    return RankedScope(snapshot);
  }

  void _left(int snapshot, Set<String> ids) {
    final now = state[snapshot];
    if (now == null || now.gone.containsAll(ids)) return;
    state = {
      ...state,
      snapshot: (
        snapshot: snapshot,
        ids: now.ids,
        gone: {...now.gone, ...ids},
        starts: now.starts,
        sections: now.sections,
        within: now.within,
      ),
    };
  }
}

/// The ranked list [scope] names, while its search keeps it.
RankedSnapshot? rankedSnapshot(Ref ref, RankedScope scope) =>
    ref.watch(rankedListProvider.select((r) => r[scope.snapshot]));

/// A ranked list is read in slices of at most this many items, each shown as an undated month of
/// its own, so the grid loads it as one chunk, without dates; a slice starting a section has its
/// header.
const rankedSlice = 500;

DateTime _sliceDay(int slice) => DateTime.utc(1970, 1 + slice);

int _sliceOf(DateTime day) => (day.year - 1970) * 12 + day.month - 1;

int _sliceEnd(RankedSnapshot ranked, int slice) =>
    slice + 1 < ranked.starts.length ? ranked.starts[slice + 1] : ranked.ids.length;

/// The sections a ranked list's grid heads, by the day standing for the first slice of each that
/// still has items: one whose items all left hands its header on.
Map<DateTime, SectionKind> rankedSections(RankedSnapshot? ranked) {
  if (ranked == null) return const {};
  final heads = <DateTime, SectionKind>{};
  SectionKind? pending;
  for (var slice = 0; slice < ranked.starts.length; slice++) {
    pending = ranked.sections[slice] ?? pending;
    final shown = ranked.ids
        .sublist(ranked.starts[slice], _sliceEnd(ranked, slice))
        .any((id) => !ranked.gone.contains(id));
    if (pending != null && shown) {
      heads[_sliceDay(slice)] = pending;
      pending = null;
    }
  }
  return heads;
}

List<LibraryDay> _rankedDays(RankedSnapshot? ranked) {
  if (ranked == null) return const [];
  final days = <LibraryDay>[];
  for (var slice = 0; slice < ranked.starts.length; slice++) {
    final count = ranked.ids
        .sublist(ranked.starts[slice], _sliceEnd(ranked, slice))
        .where((id) => !ranked.gone.contains(id))
        .length;
    if (count > 0) days.add((day: _sliceDay(slice), count: count, signature: count));
  }
  return days;
}

/// Read again only while shown, when the library changes; what is found gone leaves the list.
Future<Map<DateTime, List<MediaItem>>> _rankedChunk(Ref ref, RankedScope scope, DayChunk chunk) async {
  ref.watch(libraryGenerationProvider);
  final snapshot = scope.snapshot;
  // Not the whole snapshot: an item found gone would read every slice again.
  final ranked = ref.watch(
    rankedListProvider.select(
      (r) => switch (r[snapshot]) {
        final r? => (ids: r.ids, starts: r.starts, within: r.within),
        null => null,
      },
    ),
  );
  final slice = _sliceOf(chunk.from);
  if (ranked == null || slice >= ranked.starts.length) return {chunk.from: const []};
  final end = slice + 1 < ranked.starts.length ? ranked.starts[slice + 1] : ranked.ids.length;
  final wanted = ranked.ids.sublist(ranked.starts[slice], end);
  final items = await ref.watch(libraryClientProvider).itemsOf(wanted, within: ranked.within);
  final found = {for (final i in items) i.id};
  ref.read(rankedListProvider.notifier)._left(snapshot, {
    for (final id in wanted)
      if (!found.contains(id)) id,
  });
  final gone = ref.read(rankedListProvider)[snapshot]?.gone ?? const {};
  return {
    chunk.from: [
      for (final i in items)
        if (!gone.contains(i.id)) i,
    ],
  };
}

/// The phone's items in Android's trash, read again as the library changes.
final trashProvider = FutureProvider.autoDispose((ref) {
  ref.watch(libraryGenerationProvider);
  return ref.watch(libraryClientProvider).trashed();
});

final daysProvider = AsyncNotifierProvider.autoDispose.family<Days, List<LibraryDay>, Scope>(Days.new);

class Days extends AsyncNotifier<List<LibraryDay>> {
  Days(this.scope);

  final Scope scope;

  @override
  Future<List<LibraryDay>> build() async {
    final scope = this.scope;
    ref.cacheFor(scope);
    switch (scope) {
      case RankedScope():
        return _rankedDays(rankedSnapshot(ref, scope));
      case TrashScope():
        final items = await ref.watch(trashProvider.future);
        return [if (items.isNotEmpty) (day: _sliceDay(0), count: items.length, signature: Object.hashAll(items))];
      case SearchScope():
        final chosen = _searched(ref, scope);
        if (chosen == null) return const [];
        ref.watch(libraryGenerationProvider);
        return ref.watch(searchClientProvider).days(chosen);
      case LibraryScope():
        ref.watch(libraryGenerationProvider);
        // A person's photos change with their count, or with a change the owner made; not with each
        // face analysis stores.
        if (scope is PersonScope) {
          ref
            ..watch(personProvider(scope.id).select((p) => (p?.id, p?.photos)))
            ..watch(peopleProvider.select((p) => p.value?.changes));
        }
        final library = ref.watch(libraryClientProvider);
        if (scope == timelineScope) {
          // The first screen is drawn from the newest days ([libraryIndexProvider]); asked beside it,
          // all of them slowed its first months several times over.
          await firstFrameShown;
          await _showNewest(library);
        }
        return library.days(scope);
    }
  }

  /// A new photo is nearly always among the newest, which take a fraction of the time of every day.
  Future<void> _showNewest(LibraryClient library) async {
    if (!ref.mounted) return;
    final shown = state.value;
    if (shown == null) return;
    final newest = await library.newestDays(newestItems);
    if (ref.mounted) state = AsyncData(withNewestDays(shown, newest, asked: newestItems));
  }
}

final newestDaysProvider = FutureProvider.autoDispose<List<LibraryDay>>(
  (ref) => ref.watch(libraryClientProvider).newestDays(newestItems),
);

/// More than a screen of the smallest tiles.
const newestItems = 500;

/// First built from the newest days alone, so the first screen doesn't wait for every day. Loaded
/// months whose days moved load again first, so no month shows new counts over old items.
final libraryIndexProvider = FutureProvider.autoDispose.family<LibraryIndex, Scope>((ref, scope) async {
  ref.cacheFor(scope);
  final all = ref.watch(daysProvider(scope));
  if (scope == timelineScope && !all.hasValue && !all.hasError) {
    return LibraryIndex(await ref.watch(newestDaysProvider.future));
  }
  final index = LibraryIndex(await ref.watch(daysProvider(scope).future));
  // Days that changed again meanwhile build a newer index; this one is not shown.
  if (!ref.mounted) return index;
  // A month whose days did not move answers at once; one that fails shows its error
  // in its rows, not here.
  await Future.wait([
    for (final chunk in index.chunks)
      if (ref.exists(chunkProvider((scope, chunk))))
        ref.read(chunkProvider((scope, chunk)).future).then((_) {}, onError: (_) {}),
  ]);
  return index;
});

final chunkProvider = FutureProvider.autoDispose.family<Map<DateTime, List<MediaItem>>, (Scope, DayChunk)>((
  ref,
  key,
) async {
  final (scope, chunk) = key;
  ref.cacheFor(scope);
  if (scope is RankedScope) return _rankedChunk(ref, scope, chunk);
  if (scope is TrashScope) return {chunk.from: await ref.watch(trashProvider.future)};
  final chosen = scope is SearchScope ? _searched(ref, scope) : const <Clause>[];
  if (chosen == null) return const {};
  int signature(List<LibraryDay> days, {DateTime? since}) => Object.hashAll([
    for (final d in days)
      if (!d.day.isBefore(chunk.from) && d.day.isBefore(chunk.until) && !(since != null && d.day.isBefore(since)))
        d.signature,
  ]);
  // Loaded again only when a day of this month changed: its signatures moved. When the days first
  // arrive, after the timeline's first screen came from its newest days alone, those are compared.
  final opening = scope == timelineScope && !ref.read(daysProvider(scope)).hasValue
      ? ref.read(newestDaysProvider).value
      : null;
  ref.listen(daysProvider(scope).select((days) => days.value), (before, now) {
    if (now == null || identical(before, now)) return;
    final since = before == null ? opening?.lastOrNull?.day : null;
    final loaded = before ?? opening;
    if (loaded != null && signature(loaded, since: since) != signature(now, since: since)) ref.invalidateSelf();
  });
  final library = ref.watch(libraryClientProvider);
  final items = scope is LibraryScope
      ? await library.itemsBetween(scope, chunk.from, chunk.until)
      : await library.itemsOf(
          await ref.watch(searchClientProvider).between(chosen, chunk.from, chunk.until),
          within: collectionsOf(chosen),
        );
  final byDay = <DateTime, List<MediaItem>>{};
  for (final item in items) {
    final at = item.capturedAt;
    byDay.putIfAbsent(DateTime.utc(at.year, at.month, at.day), () => []).add(item);
  }
  return byDay;
});

/// How long a scope's data outlives its last watcher, so scrolling back or reopening a
/// page doesn't load it again. The timeline's stays for the app's life; Hidden's goes at
/// once, so hidden items are not kept in memory after leaving it.
const scopeCache = Duration(seconds: 30);

extension on Ref {
  void cacheFor(Scope scope) => switch (scope) {
    HiddenScope() => null,
    TimelineScope() => keepAlive(),
    _ => keepFor(scopeCache),
  };
}

final originalProvider = FutureProvider.autoDispose.family<Opened, String>(
  (ref, id) => ref.watch(viewerClientProvider).viewOriginal(id),
);

final readProgressProvider = Provider.autoDispose.family<ReadProgress?, String>(
  (ref, id) => ref.watch(
    activityProvider.select((activity) {
      for (final w in activity.value?.now ?? const <WorkNow>[]) {
        if (w.itemId == id && w.stage == WorkStage.opening) return (bytes: w.bytes, total: w.total);
      }
      return null;
    }),
  ),
);

final libraryGenerationProvider = Provider(
  (ref) => ref.watch(statusProvider.select((s) => s.value?.libraryGeneration ?? 0)),
);

/// Asked for once the first frame shows: its first value takes the engine over a second,
/// which slowed the first screen.
final statusProvider = StreamProvider((ref) async* {
  final library = ref.watch(libraryClientProvider);
  await firstFrameShown;
  yield* library.status();
});

/// Pushed only while watched; the one listener of the engine's activity channel.
final activityProvider = StreamProvider.autoDispose((ref) => ref.watch(deviceClientProvider).activity());

final analysisStageProvider = Provider.autoDispose<StageStatus?>(
  (ref) => ref.watch(statusProvider.select((s) => s.value?.stages.where((s) => s.stage == Stage.analysis).firstOrNull)),
);

final appVersionProvider = FutureProvider((ref) => ref.watch(deviceClientProvider).appVersion());

final placesProvider = FutureProvider.autoDispose((ref) => ref.watch(searchClientProvider).places());
final camerasProvider = FutureProvider.autoDispose((ref) => ref.watch(searchClientProvider).cameras());
final yearsProvider = FutureProvider.autoDispose((ref) => ref.watch(searchClientProvider).years());

final secureScreenProvider = Provider.autoDispose<void>((ref) {
  final device = ref.watch(deviceClientProvider);
  unawaited(device.setSecureScreen(on: true));
  ref.onDispose(() => unawaited(device.setSecureScreen(on: false)));
});
