// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/export.dart';
import '../domain/models/mark.dart';
import 'command.dart';
import 'engine_providers.dart';

/// Nothing to refresh: a mark moves the library generation, which the grids and the viewer follow.
final marksProvider = NotifierProvider<Marks, void>(Marks.new);

class Marks extends Notifier<void> {
  @override
  void build() {}

  Future<({Set<String> changed, Set<String> notReady})> set(Set<String> ids, Mark mark, {required bool on}) =>
      ref.command((read) => read(choicesClientProvider).setMark(ids, mark, on: on));
}

enum Export { share, save }

final exportingProvider = NotifierProvider<Exporting, Map<String, Export>>(Exporting.new);

class Exporting extends Notifier<Map<String, Export>> {
  @override
  Map<String, Export> build() => const {};

  Future<ExportOutcome> share(Set<String> ids, {required bool originals}) {
    final sharing = ref.command((read) => read(viewerClientProvider).share(ids, originals: originals));
    return originals ? _while(ids, Export.share, sharing) : sharing;
  }

  Future<ExportOutcome> save(Set<String> ids) =>
      _while(ids, Export.save, ref.command((read) => read(viewerClientProvider).save(ids)));

  Future<void> cancel() => ref.command((read) => read(viewerClientProvider).cancelExport());

  Stream<ExportProgress> progress() => ref.container.read(viewerClientProvider).exportProgress();

  Future<ExportOutcome> _while(Set<String> ids, Export export, Future<ExportOutcome> work) async {
    state = {...state, for (final id in ids) id: export};
    try {
      return await work;
    } finally {
      state = {
        for (final MapEntry(:key, :value) in state.entries)
          if (!ids.contains(key)) key: value,
      };
    }
  }
}
