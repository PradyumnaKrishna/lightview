// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/health.dart';
import '../domain/models/outcome.dart';
import '../domain/models/repair.dart';
import 'command.dart';
import 'device_providers.dart';
import 'engine_providers.dart';
import 'folders_providers.dart';

final healthProvider = AsyncNotifierProvider.autoDispose<Health, HealthReport>(Health.new);

class Health extends AsyncNotifier<HealthReport> {
  @override
  Future<HealthReport> build() => ref.watch(healthClientProvider).health();

  Future<Outcome<void>> fixCheck(CheckKind kind, {bool onMobileData = false}) => ref.command(
    (read) => read(healthClientProvider).fixCheck(kind, onMobileData: onMobileData),
    refresh: [healthProvider],
  );

  Future<void> ignoreCheck(CheckKind kind, {required bool ignored}) =>
      ref.command((read) => read(healthClientProvider).ignoreCheck(kind, ignored: ignored), refresh: [healthProvider]);

  Future<int> resolveHeldSweep(int folderId, {required bool hide}) => ref.command(
    (read) => read(sourcesClientProvider).resolveHeldSweep(folderId, hide: hide),
    refresh: [healthProvider],
  );

  Future<Outcome<void>> indexFolder(int folderId, {bool onMobileData = false}) => ref.command(
    (read) => read(sourcesClientProvider).indexFolder(folderId, onMobileData: onMobileData),
    refresh: [healthProvider],
  );
}

final problemsProvider = AsyncNotifierProvider.autoDispose.family<ProblemFiles, List<ProblemFile>, ProblemGroup>(
  ProblemFiles.new,
);

class ProblemFiles extends AsyncNotifier<List<ProblemFile>> {
  ProblemFiles(this.group);

  final ProblemGroup group;

  @override
  Future<List<ProblemFile>> build() => ref.watch(healthClientProvider).problems(group);

  Future<int> retry({Set<String>? ids}) => ref.command(
    (read) => read(healthClientProvider).retryProblems(group, ids: ids),
    refresh: [problemsProvider(group), healthProvider],
  );

  Future<void> ignore({Set<String>? ids, required bool ignored}) => ref.command(
    (read) => read(healthClientProvider).ignoreProblems(group, ids: ids, ignored: ignored),
    refresh: [problemsProvider(group), healthProvider],
  );
}

/// In one library folder, or (null) in all.
final goneProvider = AsyncNotifierProvider.autoDispose.family<GoneFiles, ({List<GoneFile> files, int hidden}), int?>(
  GoneFiles.new,
);

class GoneFiles extends AsyncNotifier<({List<GoneFile> files, int hidden})> {
  GoneFiles(this.folderId);

  final int? folderId;

  @override
  Future<({List<GoneFile> files, int hidden})> build() {
    ref.watch(libraryGenerationProvider);
    return ref.watch(healthClientProvider).gone(folderId: folderId);
  }

  Future<GoneDeletion> delete(Set<int> ids) => ref.command(
    (read) => read(healthClientProvider).deleteGone(ids),
    refresh: [goneProvider(folderId), healthProvider, libraryFoldersProvider],
  );
}

final repairsProvider = NotifierProvider<Repairs, void>(Repairs.new);

class Repairs extends Notifier<void> {
  @override
  void build() {}

  Future<List<RepairOffer>> offers(Set<String> itemIds) =>
      ref.command((read) => read(healthClientProvider).repairs(itemIds));

  Future<int> run(Set<String> itemIds, Set<String> ids) =>
      ref.command((read) => read(healthClientProvider).repair(itemIds, ids), refresh: [storageProvider]);
}
