// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/library_index.dart';
import '../domain/models/album.dart';
import '../domain/models/folder_entry.dart';
import '../domain/models/health.dart';
import '../domain/models/library_day.dart';
import '../domain/models/media_item.dart';
import '../domain/models/scope.dart';
import '../infrastructure/engine/engine_client.dart';
import '../infrastructure/engine/fake_engine.dart';

/// The engine the app talks to: the fake until the Pigeon contract lands; tests override it.
final engineProvider = Provider<EngineClient>((ref) => FakeEngine());

/// A scope's days with items, newest first: its whole extent, before any item loads.
final daysProvider = FutureProvider.autoDispose.family<List<LibraryDay>, Scope>((ref, scope) {
  ref.cacheFor(scope);
  return ref.watch(engineProvider).days(scope);
});

/// A scope's days indexed: where each item is, for its grid and the viewer alike.
final libraryIndexProvider = FutureProvider.autoDispose.family<LibraryIndex, Scope>((ref, scope) async {
  ref.cacheFor(scope);
  return LibraryIndex(await ref.watch(daysProvider(scope).future));
});

/// The items of one month of a scope, by day; loaded when a row first needs it.
final chunkProvider = FutureProvider.autoDispose.family<Map<DateTime, List<MediaItem>>, (Scope, DayChunk)>((
  ref,
  key,
) async {
  final (scope, chunk) = key;
  ref.cacheFor(scope);
  final items = await ref.watch(engineProvider).itemsBetween(scope, chunk.from, chunk.until);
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
  void cacheFor(Scope scope) {
    if (scope.kind == ScopeKind.hidden) return;
    final link = keepAlive();
    if (scope.kind == ScopeKind.timeline) return;
    Timer? timer;
    onCancel(() => timer = Timer(scopeCache, link.close));
    onResume(() => timer?.cancel());
    onDispose(() => timer?.cancel());
  }
}

/// Albums, most recently changed first.
final albumsProvider = FutureProvider.autoDispose<List<AlbumSummary>>((ref) => ref.watch(engineProvider).albums());

/// The folders directly inside a path ("" for the library folder).
final foldersProvider = FutureProvider.autoDispose.family<List<FolderEntry>, String>(
  (ref, path) => ref.watch(engineProvider).folders(path),
);

/// The library's state, for cards, Settings and Activity.
final statusProvider = StreamProvider((ref) => ref.watch(engineProvider).status());

/// The user's settings.
final settingsProvider = StreamProvider((ref) => ref.watch(engineProvider).settings());

final previewEstimatesProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).previewEstimates());
final storageProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).storage());
final runsProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).runs());

/// What work is doing now, only while Activity listens.
final activityProvider = StreamProvider.autoDispose((ref) => ref.watch(engineProvider).activity());
final backupFolderProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).backupFolder());
final backupSizesProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).backupSizes());

/// Library health's top level, and one problem group's files.
final healthProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).health());
final problemsProvider = FutureProvider.autoDispose.family<List<ProblemFile>, ProblemGroup>(
  (ref, group) => ref.watch(engineProvider).problems(group),
);

/// The signed-in account (null when signed out), the library folders and the kept crypt
/// remote; invalidated after the user changes them.
final accountProvider = FutureProvider((ref) => ref.watch(engineProvider).account());
final libraryFoldersProvider = FutureProvider((ref) {
  // Counts and listing state move as indexing runs.
  ref.watch(statusProvider);
  return ref.watch(engineProvider).libraryFolders();
});
final cryptRemoteProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).cryptRemote());
final appVersionProvider = FutureProvider((ref) => ref.watch(engineProvider).appVersion());

/// Search's filter choices: towns, cameras and years with visible items.
final placesProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).places());
final camerasProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).cameras());
final yearsProvider = FutureProvider.autoDispose((ref) => ref.watch(engineProvider).years());

/// Blocks screenshots and the recent-apps preview while anything watches it (Hidden).
final secureScreenProvider = Provider.autoDispose<void>((ref) {
  final engine = ref.watch(engineProvider);
  unawaited(engine.setSecureScreen(on: true));
  ref.onDispose(() => unawaited(engine.setSecureScreen(on: false)));
});
