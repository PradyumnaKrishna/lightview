// SPDX-License-Identifier: GPL-3.0-or-later

/// The box is in thousandths of the upright photo's width and height.
typedef Face = ({String itemId, String key, int x0, int y0, int x1, int y1});

/// A named person or a group nobody named yet (from 2 photos).
typedef Person = ({String id, String? name, bool hidden, Face cover, int photos});

/// [moves] maps old IDs to new for this session. Both come together, so they always agree.
typedef PeopleShown = ({List<Person> people, Map<String, String> moves, int changes});

/// Who may be a person, for Review: a group nobody named, or another person who looks
/// alike ([person], "Same person?", where yes is a merge). [group] is the group's or that
/// person's ID; [faces] least like the person first (so a mistake shows), up to 20 of a
/// person's; [score] how alike they are on average, 0 to 1.
typedef Suggestion = ({String group, List<Face> faces, double score, bool person});

/// A [Suggestion] put to person [personId], in Review all.
typedef Question = ({String personId, Suggestion suggestion});

/// Whether [id] is a group nobody named yet, rather than a person.
bool isGroupId(String id) => id.startsWith('group:');

/// A face in an item, and who it is: [personId] null for no one yet; a group's ID when it is in
/// one nobody named; [personHidden] when that person is hidden, whose faces don't show;
/// [atBack] for a small face nobody named, which the photo's details leave out.
typedef FaceInItem = ({Face face, String? personId, String? name, bool personHidden, bool atBack});

/// [settings]: Android won't ask again, so asking opens the app's system settings page.
enum ContactsAccess { allowed, ask, settings }

/// What a change to a person did.
sealed class PersonOutcome {
  const PersonOutcome();
}

/// Done, to person [id]: a group the user changed becomes a person with a new ID, which
/// pages showing the group move to. [undo], for a merge or a Review answer: what
/// the engine's undo takes to take it back, while its toast shows. People shows the change
/// once its [PeopleShown.changes] reaches [change].
final class PersonDone extends PersonOutcome {
  const PersonDone(this.id, {this.undo, required this.change});
  final String id;
  final int? undo;
  final int change;
}

/// No such person now: regrouping may have renamed a group.
final class PersonNotFound extends PersonOutcome {
  const PersonNotFound();
}

/// The name was blank or over 100 characters.
final class PersonBadName extends PersonOutcome {
  const PersonBadName();
}
