// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v4: People. Regenerate: dart run pigeon --input pigeons/people.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/people.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/people/People.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.people'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// The box is in thousandths of the upright photo's width and height.
class FaceMessage {
  FaceMessage({
    required this.itemId,
    required this.key,
    required this.x0,
    required this.y0,
    required this.x1,
    required this.y1,
  });

  String itemId;
  String key;
  int x0;
  int y0;
  int x1;
  int y1;
}

/// A person, or an unnamed group (from 2 photos); [name] null until named.
class PersonMessage {
  PersonMessage({required this.id, required this.hidden, required this.cover, required this.photos});

  String id;
  String? name;
  bool hidden;
  FaceMessage cover;
  int photos;
}

/// A group, or another person ([person]: "Same person?", where yes is a merge), that may be
/// a person, for Review: its ID, its faces (least like the person first, so a mistake
/// shows), and how alike it is on average (0–1).
class SuggestionMessage {
  SuggestionMessage({required this.group, required this.faces, required this.score, required this.person});

  String group;
  List<FaceMessage> faces;
  double score;
  bool person;
}

class QuestionMessage {
  QuestionMessage({required this.personId, required this.suggestion});

  String personId;
  SuggestionMessage suggestion;
}

class PeopleMessage {
  PeopleMessage({required this.people, required this.moves, required this.changes});

  /// Named people first, then the rest, each by most photos; hidden ones included and marked.
  List<PersonMessage> people;

  /// Read with [people], so the two agree.
  Map<String, String> moves;

  /// A change answered with [PersonOutcomeMessage.change] shows once this reaches it.
  int changes;
}

/// [personId] null: no one yet; [atBack] for a small face nobody named.
class FaceInItemMessage {
  FaceInItemMessage({required this.face, required this.personHidden, required this.atBack});

  FaceMessage face;
  String? personId;
  String? name;
  bool personHidden;
  bool atBack;
}

/// done: a group the user changed becomes a person with a new ID; badName: blank or over 100 characters.
enum PersonResult { done, notFound, badName }

class PersonOutcomeMessage {
  PersonOutcomeMessage({required this.result, required this.change});

  PersonResult result;
  String? id;
  int change;

  /// For a merge or an answer: what [PeopleApi.undo] takes, while its toast shows.
  int? undo;
}

/// [settings]: Android won't ask again, so asking opens the app's system settings page.
enum ContactsAccessMessage { allowed, ask, settings }

@EventChannelApi()
abstract class PeopleEvents {
  /// Everyone now, then after each change.
  PeopleMessage people();
}

@HostApi()
abstract class PeopleApi {
  /// Most alike first, at most 20.
  @async
  List<SuggestionMessage> suggestions(String personId);

  /// The one that would place most faces first.
  @async
  List<QuestionMessage> questions();

  @async
  int questionCount();

  /// [id] may be a group, which becomes a person.
  @async
  PersonOutcomeMessage answer(String id, List<String> yes, List<String> no);

  /// Most alike first, at most 5.
  @async
  List<String> candidates(String faceKey);

  /// Clear faces first, one per shot, spread over days; then the others, best first; then repeats of a shot.
  @async
  List<FaceMessage> personFaces(String personId);

  /// Left to right; none for a hidden item.
  @async
  List<FaceInItemMessage> facesIn(String itemId);

  /// Null while there is none.
  @async
  String? faceImage(String faceKey);

  /// An empty [name] takes the name away.
  @async
  PersonOutcomeMessage rename(String id, String name);

  @async
  PersonOutcomeMessage setHidden(String id, bool hidden);

  @async
  PersonOutcomeMessage setCover(String id, String faceKey);

  @async
  PersonOutcomeMessage decide(String id, List<String> faceKeys, bool confirmed);

  @async
  PersonOutcomeMessage removeItems(String id, List<String> itemIds);

  /// A new person of [faceKeys], named [name]; its ID.
  @async
  PersonOutcomeMessage newPerson(List<String> faceKeys, String name);

  @async
  void ignoreFace(String faceKey, bool ignored);

  /// [into] keeps its name, else takes the first of theirs.
  @async
  PersonOutcomeMessage merge(String into, List<String> others);

  /// Takes back the merge or answer [undo] names.
  @async
  void undo(int undo);
}

/// Names only, read per search and never kept, logged or synced.
@HostApi()
abstract class ContactsApi {
  ContactsAccessMessage contactsAccess();

  /// Returns once Android's dialog answers or the settings page opens.
  @async
  ContactsAccessMessage askForContacts();

  /// Any case, alphabetical, at most [limit]; none without access.
  @async
  List<String> contactNames(String query, int limit);
}
