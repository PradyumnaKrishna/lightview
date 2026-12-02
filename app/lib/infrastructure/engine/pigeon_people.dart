// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/people.dart';
import 'clients.dart';
import 'pigeon/people.g.dart' as pigeon;

/// People over contract v4: the only code that imports the people Pigeon file.
class PigeonPeople implements PeopleClient {
  /// [api] and [contacts] are the generated ones.
  PigeonPeople([pigeon.PeopleApi? api, pigeon.ContactsApi? contacts])
    : _api = api ?? pigeon.PeopleApi(),
      _contacts = contacts ?? pigeon.ContactsApi();

  final pigeon.PeopleApi _api;
  final pigeon.ContactsApi _contacts;

  @override
  Stream<PeopleShown> people() =>
      pigeon.people().map((m) => (people: [for (final p in m.people) _person(p)], moves: m.moves, changes: m.changes));

  @override
  Future<List<Suggestion>> suggestions(String personId) async => [
    for (final s in await _api.suggestions(personId)) _suggestion(s),
  ];

  @override
  Future<List<Question>> questions() async => [
    for (final q in await _api.questions()) (personId: q.personId, suggestion: _suggestion(q.suggestion)),
  ];

  @override
  Future<int> questionCount() => _api.questionCount();

  @override
  Future<PersonOutcome> answer(String id, {required List<Face> yes, required List<Face> no}) async =>
      _outcome(await _api.answer(id, [for (final f in yes) f.key], [for (final f in no) f.key]));

  @override
  Future<List<String>> candidates(Face face) => _api.candidates(face.key);

  @override
  Future<List<Face>> personFaces(String personId) async => [for (final f in await _api.personFaces(personId)) _face(f)];

  @override
  Future<List<FaceInItem>> facesIn(String itemId) async => [
    for (final f in await _api.facesIn(itemId))
      (face: _face(f.face), personId: f.personId, name: f.name, personHidden: f.personHidden, atBack: f.atBack),
  ];

  @override
  Future<String?> faceImage(Face face) => _api.faceImage(face.key);

  @override
  Future<PersonOutcome> rename(String id, String name) async => _outcome(await _api.rename(id, name));

  @override
  Future<PersonOutcome> setHidden(String id, bool hidden) async => _outcome(await _api.setHidden(id, hidden));

  @override
  Future<PersonOutcome> setCover(String id, Face face) async => _outcome(await _api.setCover(id, face.key));

  @override
  Future<PersonOutcome> decide(String id, List<Face> faces, {required bool confirmed}) async =>
      _outcome(await _api.decide(id, [for (final f in faces) f.key], confirmed));

  @override
  Future<PersonOutcome> removeItems(String id, Set<String> itemIds) async =>
      _outcome(await _api.removeItems(id, itemIds.toList()));

  @override
  Future<PersonOutcome> newPerson(List<Face> faces, String name) async =>
      _outcome(await _api.newPerson([for (final f in faces) f.key], name));

  @override
  Future<void> ignoreFace(Face face, {required bool ignored}) => _api.ignoreFace(face.key, ignored);

  @override
  Future<PersonOutcome> merge(String into, List<String> others) async => _outcome(await _api.merge(into, others));

  @override
  Future<void> undo(int undo) => _api.undo(undo);

  @override
  Future<ContactsAccess> contactsAccess() async => _access(await _contacts.contactsAccess());

  @override
  Future<ContactsAccess> askForContacts() async => _access(await _contacts.askForContacts());

  @override
  Future<List<String>> contactNames(String query, int limit) => _contacts.contactNames(query, limit);
}

ContactsAccess _access(pigeon.ContactsAccessMessage m) => switch (m) {
  pigeon.ContactsAccessMessage.allowed => ContactsAccess.allowed,
  pigeon.ContactsAccessMessage.ask => ContactsAccess.ask,
  pigeon.ContactsAccessMessage.settings => ContactsAccess.settings,
};

Face _face(pigeon.FaceMessage m) => (itemId: m.itemId, key: m.key, x0: m.x0, y0: m.y0, x1: m.x1, y1: m.y1);

Suggestion _suggestion(pigeon.SuggestionMessage m) =>
    (group: m.group, faces: [for (final f in m.faces) _face(f)], score: m.score, person: m.person);

Person _person(pigeon.PersonMessage m) =>
    (id: m.id, name: m.name, hidden: m.hidden, cover: _face(m.cover), photos: m.photos);

PersonOutcome _outcome(pigeon.PersonOutcomeMessage m) => switch (m.result) {
  // The host sends an ID with every person done.
  pigeon.PersonResult.done => PersonDone(m.id!, undo: m.undo, change: m.change),
  pigeon.PersonResult.notFound => const PersonNotFound(),
  pigeon.PersonResult.badName => const PersonBadName(),
};
