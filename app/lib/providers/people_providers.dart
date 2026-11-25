// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/people.dart';
import '../domain/models/settings.dart';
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

/// The named people People shows, whose names naming suggests and the picker lists.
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

/// Split's parts of person [id], asked again as people change.
final partsProvider = FutureProvider.autoDispose.family<List<Part>, String>((ref, id) {
  ref.watch(peopleProvider.select((p) => p.value));
  return ref.watch(peopleClientProvider).parts(id);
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

/// The faces in an item, asked again whenever people change (a face named, moved or
/// ignored).
final facesInProvider = FutureProvider.autoDispose.family<List<FaceInItem>, String>((ref, itemId) {
  ref.watch(peopleProvider.select((p) => p.value));
  return ref.watch(peopleClientProvider).facesIn(itemId);
});

/// The fewest photos a group not named yet is in to show on People itself.
const bigGroup = 10;

/// The groups Who's who? asks about, biggest first.
final whosWhoProvider = Provider.autoDispose<List<Person>?>(
  (ref) => ref.watch(visiblePeopleProvider)?.where((p) => p.name == null).take(15).toList(),
);

/// Whether People offers Who's who?: nobody named yet, at least five groups of [bigGroup]
/// photos, and the offer never closed on this phone.
final whosWhoOfferProvider = Provider.autoDispose<bool>((ref) {
  final people = ref.watch(visiblePeopleProvider);
  if (people == null || people.any((p) => p.name != null)) return false;
  if (people.where((p) => p.photos >= bigGroup).length < 5) return false;
  return ref.watch(settingsProvider.select((s) => s.value?.whosWhoClosed == false));
});

/// The people picked last in the picker, latest first, at most five: its Recent row. Kept
/// in the settings on this phone, so they stay across app restarts.
final recentPicksProvider = NotifierProvider<RecentPicks, List<String>>(RecentPicks.new);

class RecentPicks extends Notifier<List<String>> {
  @override
  List<String> build() => ref.watch(settingsProvider).value?.recentPeople ?? const [];

  void picked(String id) {
    state = [id, ...state.where((p) => p != id)].take(5).toList();
    unawaited(ref.read(settingsClientProvider).updateSettings(SetRecentPeople(state)));
  }
}

/// An answer given in Review: how many of [suggestion]'s faces were the person's ([yes])
/// and not ([no]); [undo] takes it back, null when the engine gave nothing to undo with.
/// [name] is the suggested person's as it was then, for "Same person as Ravi?".
typedef ReviewAnswer = ({Suggestion suggestion, int yes, int no, int? undo, String? name, bool undone});

/// Review's answers this app session, by the person reviewed, oldest first: History lists
/// them on every visit to Review until the app closes.
final reviewHistoryProvider = NotifierProvider<ReviewHistory, Map<String, List<ReviewAnswer>>>(ReviewHistory.new);

class ReviewHistory extends Notifier<Map<String, List<ReviewAnswer>>> {
  @override
  Map<String, List<ReviewAnswer>> build() => const {};

  /// Adds [answer] about person [id], by their ID after it: a group becomes a person with
  /// its first answer, so none were kept under the group's.
  void add(String id, ReviewAnswer answer) => state = {
    ...state,
    id: [...?state[id], answer],
  };

  /// Marks the answer whose undo handle is [undo] as taken back.
  void undone(int undo) => state = {
    for (final MapEntry(:key, :value) in state.entries)
      key: [
        for (final a in value)
          a.undo == undo
              ? (suggestion: a.suggestion, yes: a.yes, no: a.no, undo: a.undo, name: a.name, undone: true)
              : a,
      ],
  };
}
