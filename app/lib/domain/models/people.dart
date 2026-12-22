// SPDX-License-Identifier: GPL-3.0-or-later

/// The box is in thousandths of the upright photo's width and height.
typedef Face = ({String itemId, String key, int x0, int y0, int x1, int y1});

/// A named person or a group nobody named yet (from 2 photos). [shortName] is [name] on a search
/// chip: its first word, with its last word's initial when another visible named person shares it.
typedef Person = ({String id, String? name, String? shortName, bool hidden, Face cover, int photos});

/// [moves] maps old IDs to new for this session. Both come together, so they always agree.
typedef PeopleShown = ({List<Person> people, Map<String, String> moves, int changes, int questionCount});

/// [faces] come least like the person first, so a mistake shows.
typedef Suggestion = ({String group, List<Face> faces, bool person});

typedef Question = ({String personId, Suggestion suggestion});

/// [personId] is null for no one yet, or a group's ID; [atBack]: a small unnamed face the details leave out.
typedef FaceInItem = ({Face face, String? personId, String? name, bool atBack});

/// [settings]: Android won't ask again, so asking opens the app's system settings page.
enum ContactsAccess { allowed, ask, settings }

sealed class PersonOutcome {
  const PersonOutcome();
}

/// A changed group becomes a person with a new [id]. [undo] is for the engine's undo while its toast
/// shows; People shows the change once [PeopleShown.changes] reaches [change].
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

final class PersonBadName extends PersonOutcome {
  const PersonBadName();
}

/// Whether each word of [query] starts a word of [name], whatever their case.
bool nameMatches(String name, String query) {
  final words = name.toLowerCase().split(_spaces);
  return query.toLowerCase().split(_spaces).every((q) => q.isEmpty || words.any((w) => w.startsWith(q)));
}

final _spaces = RegExp(r'\s+');
