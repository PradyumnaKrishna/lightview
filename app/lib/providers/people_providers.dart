// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/people.dart';
import '../domain/models/smart_features.dart';
import 'command.dart';
import 'engine_providers.dart';
import 'smart_features_providers.dart';
import 'viewer_providers.dart';

/// null until the features are known.
final peopleOnProvider = Provider.autoDispose<bool?>(
  (ref) => ref.watch(smartFeaturesProvider).value?.any((f) => f.feature == Feature.people && f.state is FeatureOn),
);

final peopleFeatureProvider = Provider.autoDispose<SmartFeature?>(
  (ref) => ref.watch(
    smartFeaturesProvider.select((all) => all.value?.where((f) => f.feature == Feature.people).firstOrNull),
  ),
);

final peopleProvider = StreamNotifierProvider.autoDispose<People, PeopleShown>(People.new);

class People extends StreamNotifier<PeopleShown> {
  @override
  Stream<PeopleShown> build() => ref.watch(peopleClientProvider).people();

  /// So a page closing after a change uncovers it, not the people as they were. Gives up after a second: the
  /// stream may have failed.
  Future<void> showing(PersonDone done) async {
    final shown = Completer<void>();
    final watching = ref.container.listen(peopleProvider, (_, now) {
      if ((now.value?.changes ?? -1) >= done.change && !shown.isCompleted) shown.complete();
    }, fireImmediately: true);
    try {
      await shown.future.timeout(const Duration(seconds: 1), onTimeout: () {});
    } finally {
      watching.close();
    }
  }

  Person? person(String id) => ref.container.read(personProvider(id));

  /// Someone shown other than [id] already called [name], whatever its case.
  Person? namesake(String id, String name) => state.value?.people
      .where((p) => !p.hidden && p.id != id && p.name?.toLowerCase() == name.trim().toLowerCase())
      .firstOrNull;

  /// So the faces show without waiting for this stream, which reads all of People.
  void facesChanged(String itemId) {
    final container = ref.container;
    if (container.exists(viewerItemProvider(itemId))) {
      unawaited(container.read(viewerItemProvider(itemId).notifier).readAgain());
    }
  }

  Future<PersonOutcome> answer(String id, {required List<Face> yes, required List<Face> no}) =>
      ref.command((read) => read(peopleClientProvider).answer(id, yes: yes, no: no));

  Future<List<String>> candidates(Face face) => ref.command((read) => read(peopleClientProvider).candidates(face));

  Future<List<FaceInItem>> facesIn(String itemId) => ref.command((read) => read(peopleClientProvider).facesIn(itemId));

  /// An empty [name] takes the name away.
  Future<PersonOutcome> rename(String id, String name) =>
      ref.command((read) => read(peopleClientProvider).rename(id, name));

  Future<PersonOutcome> setHidden(String id, {required bool hidden}) =>
      ref.command((read) => read(peopleClientProvider).setHidden(id, hidden));

  Future<PersonOutcome> setCover(String id, Face face) =>
      ref.command((read) => read(peopleClientProvider).setCover(id, face));

  Future<PersonOutcome> decide(String id, List<Face> faces, {required bool confirmed}) =>
      ref.command((read) => read(peopleClientProvider).decide(id, faces, confirmed: confirmed));

  Future<PersonOutcome> removeItems(String id, Set<String> itemIds) =>
      ref.command((read) => read(peopleClientProvider).removeItems(id, itemIds));

  Future<PersonOutcome> newPerson(List<Face> faces, String name) =>
      ref.command((read) => read(peopleClientProvider).newPerson(faces, name));

  Future<void> ignoreFace(Face face, {required bool ignored}) =>
      ref.command((read) => read(peopleClientProvider).ignoreFace(face, ignored: ignored));

  Future<PersonOutcome> merge(String into, List<String> others) =>
      ref.command((read) => read(peopleClientProvider).merge(into, others));

  Future<void> undo(int undo) => ref.command((read) => read(peopleClientProvider).undo(undo));

  Future<ContactsAccess> contactsAccess() => ref.command((read) => read(peopleClientProvider).contactsAccess());

  Future<ContactsAccess> askForContacts() => ref.command((read) => read(peopleClientProvider).askForContacts());

  Future<List<String>> contactNames(String query, int limit) =>
      ref.command((read) => read(peopleClientProvider).contactNames(query, limit));
}

/// Hidden people left out; null until people first arrive.
final visiblePeopleProvider = NotifierProvider.autoDispose<_VisiblePeople, List<Person>?>(_VisiblePeople.new);

class _VisiblePeople extends Notifier<List<Person>?> {
  @override
  List<Person>? build() => ref.watch(peopleProvider).value?.people.where((p) => !p.hidden).toList();

  @override
  bool updateShouldNotify(List<Person>? previous, List<Person>? next) => !listEquals(previous, next);
}

final peopleByIdProvider = Provider.autoDispose<Map<String, Person>>(
  (ref) => {for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[]) p.id: p},
);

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

/// What Review answered since the app started, as the engine goes on asking it until it has regrouped: a question, or
/// the ID of a person merged away.
final answeredProvider = NotifierProvider<Answered, Set<String>>(Answered.new);

class Answered extends Notifier<Set<String>> {
  @override
  Set<String> build() => const {};

  /// A group that gained faces since is another question.
  static String keyOf(Question q) => '${q.personId}|${q.suggestion.group}|${q.suggestion.faces.length}';

  void add(Question q, {String? merged}) => state = {...state, keyOf(q), ?merged};

  void takeBack(Question q, {String? merged}) => state = {...state}
    ..remove(keyOf(q))
    ..remove(merged);
}

/// The one that would place most faces first. Read again as people change: Review keeps its own queue.
final questionsProvider = FutureProvider.autoDispose<List<Question>>((ref) async {
  ref.watch(peopleProvider.select((p) => p.value));
  final answered = ref.watch(answeredProvider);
  return [
    for (final q in await ref.watch(peopleClientProvider).questions())
      if (!answered.contains(Answered.keyOf(q)) &&
          !answered.contains(q.personId) &&
          !answered.contains(q.suggestion.group))
        q,
  ];
});

/// Carried on [peopleProvider], so People shows Review without a second round-trip.
final questionCountProvider = Provider.autoDispose<int>(
  (ref) => ref.watch(peopleProvider.select((p) => p.value?.questionCount ?? 0)),
);

final personFacesProvider = FutureProvider.autoDispose.family<List<Face>, String>(
  (ref, id) => ref.watch(peopleClientProvider).personFaces(id),
);

/// Kept while anything shows that face, so a grid rebuilding asks only once.
final faceImageProvider = FutureProvider.autoDispose.family<String?, Face>(
  (ref, face) => ref.watch(peopleClientProvider).faceImage(face),
);
