// SPDX-License-Identifier: GPL-3.0-or-later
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

/// Everyone People shows: hidden people left out. Null until people first arrive.
final visiblePeopleProvider = Provider.autoDispose<List<Person>?>(
  (ref) => ref.watch(peopleProvider.select((v) => v.value?.where((p) => !p.hidden).toList())),
);

/// The named people People shows: the picker lists them, and a typed name is checked against them.
final namedPeopleProvider = Provider.autoDispose<List<Person>>(
  (ref) => [
    for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[])
      if (p.name != null) p,
  ],
);

/// Where people moved this session, old ID to new: a group the user changes becomes a
/// person with a new ID, and pages opened on the group follow it.
final personMovesProvider = NotifierProvider<PersonMoves, Map<String, String>>(PersonMoves.new);

class PersonMoves extends Notifier<Map<String, String>> {
  @override
  Map<String, String> build() => const {};

  /// Records where a change asked of person [asked] left them.
  void record(String asked, PersonOutcome outcome) {
    if (outcome case PersonDone(:final id) when id != asked) {
      state = {for (final MapEntry(:key, :value) in state.entries) key: value == asked ? id : value, asked: id};
    }
  }

  /// Forgets where [asked] went, as its change was undone: pages on it, and on what moved to it, stay on it.
  void forget(String asked) {
    final id = state[asked];
    if (id == null) return;
    state = {
      for (final MapEntry(:key, :value) in state.entries)
        if (key != asked) key: value == id ? asked : value,
    };
  }
}

/// The people a change is being asked of now ([changePerson]): until it answers, the people
/// list may have dropped them before saying where they went.
final personChangingProvider = NotifierProvider<PersonChanging, Set<String>>(PersonChanging.new);

class PersonChanging extends Notifier<Set<String>> {
  @override
  Set<String> build() => const {};

  void begin(String id) => state = {...state, id};

  void end(String id) => state = {...state}..remove(id);
}

/// Person [id] as People shows them now, following a move; null while unknown or gone.
final personProvider = Provider.autoDispose.family<Person?, String>((ref, id) {
  final now = ref.watch(personMovesProvider.select((m) => m[id])) ?? id;
  return ref.watch(peopleProvider.select((v) => v.value?.where((p) => p.id == now).firstOrNull));
});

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

/// Person [id]'s faces, clearest first.
final personFacesProvider = FutureProvider.autoDispose.family<List<Face>, String>(
  (ref, id) => ref.watch(peopleClientProvider).personFaces(id),
);

/// The picture of [Face] as a file path, or null while its photo has none. Kept while
/// anything shows that face, so a grid rebuilding asks only once.
final faceImageProvider = FutureProvider.autoDispose.family<String?, Face>(
  (ref, face) => ref.watch(peopleClientProvider).faceImage(face),
);

/// The fewest photos a group not named yet is in to show on People itself.
const bigGroup = 10;
