// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;

import '../domain/library_index.dart';
import '../domain/models/activity.dart';
import '../domain/models/export.dart';
import '../domain/models/library_day.dart';
import '../domain/models/library_status.dart';
import '../domain/models/media_item.dart';
import '../domain/models/opened.dart';
import '../domain/models/scope.dart';
import '../infrastructure/engine/clients.dart';
import '../infrastructure/engine/fake_engine.dart';
import '../infrastructure/engine/pigeon_backup.dart';
import '../infrastructure/engine/pigeon_choices.dart';
import '../infrastructure/engine/pigeon_device.dart';
import '../infrastructure/engine/pigeon_health.dart';
import '../infrastructure/engine/pigeon_library.dart';
import '../infrastructure/engine/pigeon_people.dart';
import '../infrastructure/engine/pigeon_settings.dart';
import '../infrastructure/engine/pigeon_smart_features.dart';
import '../infrastructure/engine/pigeon_sources.dart';
import '../infrastructure/engine/pigeon_sync.dart';
import '../infrastructure/engine/pigeon_viewer.dart';
import '../ui/first_frame.dart';
import 'keep_for.dart';
import 'people_providers.dart';

final libraryClientProvider = Provider<LibraryClient>((ref) => PigeonLibrary());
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

/// [gone] were found hidden or deleted since the search, and leave the list for good.
typedef RankedSnapshot = ({int snapshot, List<String> ids, Set<String> gone});

/// Photo search's latest results, item IDs in their order, kept until the next search: the grid
/// and the viewer index into them.
final rankedListProvider = NotifierProvider<RankedList, RankedSnapshot?>(RankedList.new);

class RankedList extends Notifier<RankedSnapshot?> {
  @override
  RankedSnapshot? build() => null;

  /// Replaces the last; a new scope each time, so a new search starts at its top.
  Scope keep(List<String> ids) {
    final snapshot = (state?.snapshot ?? 0) + 1;
    state = (snapshot: snapshot, ids: ids, gone: const {});
    return rankedScope(snapshot);
  }

  void _left(int snapshot, Set<String> ids) {
    final now = state;
    if (now == null || now.snapshot != snapshot || now.gone.containsAll(ids)) return;
    state = (snapshot: snapshot, ids: now.ids, gone: {...now.gone, ...ids});
  }
}

/// The ranked list [scope] names, while it is the latest.
RankedSnapshot? rankedSnapshot(Ref ref, Scope scope) =>
    ref.watch(rankedListProvider.select((r) => '${r?.snapshot}' == scope.key ? r : null));

/// A ranked list is read in slices of this many items, each shown as an undated month of its
/// own, so the grid loads it as one chunk, without headers or dates.
const rankedSlice = 500;

DateTime _sliceDay(int slice) => DateTime.utc(1970, 1 + slice);

int _sliceOf(DateTime day) => (day.year - 1970) * 12 + day.month - 1;

List<LibraryDay> _rankedDays(RankedSnapshot? ranked) {
  if (ranked == null) return const [];
  final days = <LibraryDay>[];
  for (var slice = 0; slice * rankedSlice < ranked.ids.length; slice++) {
    final count = ranked.ids
        .skip(slice * rankedSlice)
        .take(rankedSlice)
        .where((id) => !ranked.gone.contains(id))
        .length;
    if (count > 0) days.add((day: _sliceDay(slice), count: count, signature: count));
  }
  return days;
}

/// Read again only while shown, when the library changes; what is found gone leaves the list.
Future<Map<DateTime, List<MediaItem>>> _rankedChunk(Ref ref, Scope scope, DayChunk chunk) async {
  ref.watch(libraryGenerationProvider);
  final snapshot = int.parse(scope.key!);
  final ids = ref.watch(rankedListProvider.select((r) => r?.snapshot == snapshot ? r!.ids : const <String>[]));
  final start = min(_sliceOf(chunk.from) * rankedSlice, ids.length);
  final wanted = ids.sublist(start, min(start + rankedSlice, ids.length));
  final items = await ref.watch(libraryClientProvider).itemsOf(wanted);
  final found = {for (final i in items) i.id};
  ref.read(rankedListProvider.notifier)._left(snapshot, {
    for (final id in wanted)
      if (!found.contains(id)) id,
  });
  final gone = ref.read(rankedListProvider)?.gone ?? const {};
  return {
    chunk.from: [
      for (final i in items)
        if (!gone.contains(i.id)) i,
    ],
  };
}

final daysProvider = FutureProvider.autoDispose.family<List<LibraryDay>, Scope>((ref, scope) async {
  ref.cacheFor(scope);
  if (scope.kind == ScopeKind.ranked) return _rankedDays(rankedSnapshot(ref, scope));
  ref.watch(libraryGenerationProvider);
  // A person's photos change with People.
  if (scope.kind == ScopeKind.person) ref.watch(peopleProvider);
  final library = ref.watch(libraryClientProvider);
  // The first screen is drawn from the newest days ([libraryIndexProvider]); asked beside it,
  // all of them slowed its first months several times over.
  if (scope == timelineScope) await firstFrameShown;
  return library.days(scope);
});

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
  if (scope.kind == ScopeKind.ranked) return _rankedChunk(ref, scope, chunk);
  // Loaded again only when a day of this month changed: its signatures moved. Not when the
  // days first arrive, after the timeline's first screen came from its newest days alone.
  ref.listen(
    daysProvider(scope).select(
      (days) => switch (days.value) {
        null => null,
        final days => Object.hashAll([
          for (final d in days)
            if (!d.day.isBefore(chunk.from) && d.day.isBefore(chunk.until)) d.signature,
        ]),
      },
    ),
    (before, now) {
      if (before != null && now != null && before != now) ref.invalidateSelf();
    },
  );
  final items = await ref.watch(libraryClientProvider).itemsBetween(scope, chunk.from, chunk.until);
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
  void cacheFor(Scope scope) => switch (scope.kind) {
    ScopeKind.hidden => null,
    ScopeKind.timeline => keepAlive(),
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

final placesProvider = FutureProvider.autoDispose((ref) => ref.watch(libraryClientProvider).places());
final camerasProvider = FutureProvider.autoDispose((ref) => ref.watch(libraryClientProvider).cameras());
final yearsProvider = FutureProvider.autoDispose((ref) => ref.watch(libraryClientProvider).years());

final secureScreenProvider = Provider.autoDispose<void>((ref) {
  final device = ref.watch(deviceClientProvider);
  unawaited(device.setSecureScreen(on: true));
  ref.onDispose(() => unawaited(device.setSecureScreen(on: false)));
});
