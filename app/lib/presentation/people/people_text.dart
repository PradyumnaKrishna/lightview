// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/people.dart';
import '../../ui/format.dart';

// Wording shared by the People pages, the details sheet and Search.

/// What stands for a person nobody named, where a name would show.
const notNamedYet = 'Not named yet';

/// What a screen reader says for a face shown without a name, where no person is meant.
const aFace = 'Face';

const personNotFound = 'Couldn\'t find this person';

/// The person's name, or [notNamedYet].
String personName(Person p) => p.name ?? notNamedYet;

/// The person's name inside a sentence: "Not Asha", "isn't this person".
String called(Person? p) => p?.name ?? 'this person';

/// "1,204 photos".
String photosText(int n) => n == 1 ? '1 photo' : '${formatCount(n)} photos';
