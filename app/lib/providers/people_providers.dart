// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/people.dart';
import '../domain/models/smart_features.dart';
import 'engine_providers.dart';

/// null until the features are known.
final peopleOnProvider = Provider.autoDispose<bool?>(
  (ref) => ref.watch(smartFeaturesProvider).value?.any((f) => f.feature == Feature.people && f.state is FeatureOn),
);

/// People as a smart feature, for its analysis progress; null until the features are known.
final peopleFeatureProvider = Provider.autoDispose<SmartFeature?>(
  (ref) => ref.watch(
    smartFeaturesProvider.select((all) => all.value?.where((f) => f.feature == Feature.people).firstOrNull),
  ),
);

final peopleProvider = StreamProvider.autoDispose<PeopleShown>((ref) => ref.watch(peopleClientProvider).people());

/// Waits until People shows the change [done] made, so a page closing after it uncovers the
/// change, not the people as they were. Gives up after a second: the stream may have failed.
Future<void> peopleShowing(ProviderContainer container, PersonDone done) async {
  final shown = Completer<void>();
  final watching = container.listen(peopleProvider, (_, now) {
    if ((now.value?.changes ?? -1) >= done.change && !shown.isCompleted) shown.complete();
  }, fireImmediately: true);
  try {
    await shown.future.timeout(const Duration(seconds: 1), onTimeout: () {});
  } finally {
    watching.close();
  }
}

/// Hidden people left out; null until people first arrive.
final visiblePeopleProvider = NotifierProvider.autoDispose<_VisiblePeople, List<Person>?>(_VisiblePeople.new);

class _VisiblePeople extends Notifier<List<Person>?> {
  @override
  List<Person>? build() => ref.watch(peopleProvider).value?.people.where((p) => !p.hidden).toList();

  @override
  bool updateShouldNotify(List<Person>? previous, List<Person>? next) => !listEquals(previous, next);
}

/// The named people People shows: the picker lists them, and a typed name is checked against them.
final namedPeopleProvider = Provider.autoDispose<List<Person>>(
  (ref) => [
    for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[])
      if (p.name != null) p,
  ],
);

/// Follows a move; null while unknown or gone.
final personProvider = Provider.autoDispose.family<Person?, String>(
  (ref, id) => ref.watch(
    peopleProvider.select((v) {
      final now = v.value?.moves[id] ?? id;
      return v.value?.people.where((p) => p.id == now).firstOrNull;
    }),
  ),
);

/// Read once per visit: Review keeps its own queue.
final suggestionsProvider = FutureProvider.autoDispose.family<List<Suggestion>, String>(
  (ref, id) => ref.watch(peopleClientProvider).suggestions(id),
);

/// Read once per visit: Review keeps its own queue.
final questionsProvider = FutureProvider.autoDispose<List<Question>>(
  (ref) => ref.watch(peopleClientProvider).questions(),
);

/// How many questions Review all would ask now, asked again whenever people change and
/// after each answer in Review (a No changes no one).
final questionCountProvider = FutureProvider.autoDispose<int>((ref) async {
  ref.watch(peopleProvider.select((p) => p.value));
  return ref.watch(peopleClientProvider).questionCount();
});

/// Person [id]'s faces in Choose cover's order.
final personFacesProvider = FutureProvider.autoDispose.family<List<Face>, String>(
  (ref, id) => ref.watch(peopleClientProvider).personFaces(id),
);

/// The picture of [Face] as a file path, or null while its photo has none. Kept while
/// anything shows that face, so a grid rebuilding asks only once.
final faceImageProvider = FutureProvider.autoDispose.family<String?, Face>(
  (ref, face) => ref.watch(peopleClientProvider).faceImage(face),
);
