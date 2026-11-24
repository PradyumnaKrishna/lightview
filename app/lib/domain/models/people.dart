// SPDX-License-Identifier: GPL-3.0-or-later

/// The box is in thousandths of the upright photo's width and height.
typedef Face = ({String itemId, String key, int x0, int y0, int x1, int y1});

/// A named person or a group nobody named yet (from 2 photos).
typedef Person = ({String id, String? name, bool hidden, Face cover, int photos});

/// Who may be a person, for Review: a group nobody named, or another person who looks
/// alike ([person], "Same person?", where yes is a merge). [group] is the group's or that
/// person's ID; [faces] least like the person first (so a mistake shows), up to 20 of a
/// person's; [score] how alike they are on average, 0 to 1.
typedef Suggestion = ({String group, List<Face> faces, double score, bool person});

/// Part of a person for Split: [faces] grouping holds tightly together, and whether they
/// mostly came with an earlier merge ([merged]), so a wrong merge shows.
typedef Part = ({List<Face> faces, bool merged});

/// A face in an item, and who it is: [personId] null for no one yet; [personHidden] when
/// that person is hidden, whose faces don't show.
typedef FaceInItem = ({Face face, String? personId, String? name, bool personHidden});

/// What a change to a person did.
sealed class PersonOutcome {
  const PersonOutcome();
}

/// Done, to person [id]: a group the user changed becomes a person with a new ID, which
/// pages showing the group move to. [undo], for a merge or a Review answer: what
/// the engine's undo takes to take it back, while its toast or Review's History shows.
final class PersonDone extends PersonOutcome {
  const PersonDone(this.id, {this.undo});
  final String id;
  final int? undo;
}

/// No such person now: regrouping may have renamed a group.
final class PersonNotFound extends PersonOutcome {
  const PersonNotFound();
}

/// The name was blank or over 100 characters.
final class PersonBadName extends PersonOutcome {
  const PersonBadName();
}
