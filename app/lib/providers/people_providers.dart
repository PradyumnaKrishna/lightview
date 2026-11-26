// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/people.dart';
import '../domain/models/smart_features.dart';
import 'engine_providers.dart';

/// null until the features are known.
final peopleOnProvider = Provider.autoDispose<bool?>(
  (ref) => ref.watch(smartFeaturesProvider).value?.any((f) => f.feature == Feature.people && f.state is FeatureOn),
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

/// The faces in an item but hidden people's, asked again whenever people change (a face
/// named, moved or ignored).
final facesInProvider = FutureProvider.autoDispose.family<List<FaceInItem>, String>((ref, itemId) async {
  ref.watch(peopleProvider.select((p) => p.value));
  return [
    for (final f in await ref.watch(peopleClientProvider).facesIn(itemId))
      if (!f.personHidden) f,
  ];
});

/// The face held down in the details sheet, which the viewer rings on its photo. The sheet is
/// a route over the viewer, so it can't be widget state.
final heldFaceProvider = NotifierProvider.autoDispose<HeldFace, FaceInItem?>(HeldFace.new);

class HeldFace extends Notifier<FaceInItem?> {
  @override
  FaceInItem? build() => null;

  void hold(FaceInItem? face) => state = face;
}

/// The fewest photos a group not named yet is in to show on People itself.
const bigGroup = 10;
