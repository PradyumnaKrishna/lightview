// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';

/// What a question asks: whether [group]'s faces are [person], or whether [other] is.
String questionText(AppLocalizations l10n, Suggestion group, Person person, Person? other) =>
    switch ((group.person, person.name, other?.name)) {
      (true, _, final other?) => l10n.peopleSamePersonAs(other),
      (true, _, null) => l10n.peopleSamePerson,
      (false, final name?, _) => l10n.peopleAreThese(name),
      (false, null, _) => l10n.peopleAreTheseSamePerson,
    };

String called(AppLocalizations l10n, Person? p) => p?.name ?? l10n.peopleThisPerson;
