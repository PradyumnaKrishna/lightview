// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Makes [change], asked of [person]: a group's new ID is recorded for pages on it to
/// follow, and [done] is said, with Undo when [undo] gives an action. A person gone meanwhile
/// is said instead, and [context]'s page closes when [close]. A refused name is left to the
/// caller, which asks again.
Future<PersonOutcome> changePerson(
  BuildContext context,
  FutureOr<PersonOutcome> change, {
  String? person,
  String? done,
  VoidCallback? Function(PersonDone outcome)? undo,
  bool close = true,
}) async {
  final moves = ProviderScope.containerOf(context, listen: false).read(personMovesProvider.notifier);
  final outcome = await change;
  if (person != null) moves.record(person, outcome);
  if (!context.mounted) return outcome;
  switch (outcome) {
    case PersonDone():
      if (done != null) {
        final action = undo?.call(outcome);
        showToast(context, done, kind: ToastKind.success, action: action == null ? null : ('Undo', action));
      }
    case PersonNotFound():
      showToast(context, personNotFound, kind: ToastKind.error);
      if (close) context.pop();
    case PersonBadName():
      break;
  }
  return outcome;
}

/// Merges [others] into [into], named [name] unless it is empty ([PeopleClient.merge]), with
/// "Merged" and Undo; the page on [person] (by default [into]) follows.
Future<PersonOutcome> mergePeople(
  BuildContext context, {
  required String into,
  required List<String> others,
  String? person,
  String name = '',
  bool close = true,
}) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(
    context,
    people.merge(into, others, name: name),
    person: person ?? into,
    done: 'Merged',
    undo: (outcome) => switch (outcome.undo) {
      final undo? => () => people.undo(undo),
      null => null,
    },
    close: close,
  );
}

/// Hides [person]: back to People, with "Hidden" and Undo.
Future<void> hidePerson(BuildContext context, Person person) async {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  final outcome = await changePerson(
    context,
    people.setHidden(person.id, true),
    person: person.id,
    done: 'Hidden',
    undo: (outcome) =>
        () => people.setHidden(outcome.id, false),
  );
  if (outcome is PersonDone && context.mounted) context.pop();
}

/// Says the faces of person [id] in items [itemIds] are not theirs, for good (a person
/// page's selection, "Not Asha"); then the picker asks "Who is it?", or Skip, and moves those
/// faces there.
Future<void> notThisPerson(BuildContext context, String id, Set<String> itemIds) async {
  // The selection that started this goes once its photos leave the grid: carry on over the page.
  context = ModalRoute.of(context)!.subtreeContext!;
  final container = ProviderScope.containerOf(context, listen: false);
  final people = container.read(peopleClientProvider);
  final person = container.read(personProvider(id));
  if (person == null) return;
  // Asked before they leave: afterwards they are no one's, or another group's.
  final faces = [
    for (final item in itemIds)
      for (final f in await people.facesIn(item))
        if (f.personId == person.id) f.face,
  ];
  if (!context.mounted) return;
  final outcome = await changePerson(context, people.removeItems(person.id, itemIds), person: person.id);
  if (outcome is! PersonDone || !context.mounted) return;
  final n = itemIds.length;
  final pick = faces.isEmpty
      ? null
      : await pickPerson(
          context,
          face: faces.first,
          title: 'Who is it?',
          message: n == 1 ? '1 photo isn\'t ${called(person)}.' : '${formatCount(n)} photos aren\'t ${called(person)}.',
          exclude: {person.id},
          skip: true,
        );
  if (!context.mounted) return;
  if (pick == null) {
    showToast(context, n == 1 ? 'Removed 1 photo' : 'Removed ${formatCount(n)} photos');
  } else {
    await moveFaces(context, faces, pick);
  }
}

/// Makes [faces] the person the user [pick]ed, for good: a person, or a new one with the
/// name typed. Says where they went, and remembers the pick for the picker's Recent.
Future<PersonOutcome> moveFaces(BuildContext context, List<Face> faces, PersonPick pick) async {
  final container = ProviderScope.containerOf(context, listen: false);
  final people = container.read(peopleClientProvider);
  final outcome = await changePerson(
    context,
    switch (pick) {
      PickedPerson(:final person) => people.decide(person.id, faces, confirmed: true),
      NewPersonPick(:final name) => people.newPerson(faces, name),
    },
    person: switch (pick) {
      PickedPerson(:final person) => person.id,
      NewPersonPick() => null,
    },
    done: switch (pick) {
      PickedPerson(:final person) => 'Moved to ${called(person)}',
      NewPersonPick(:final name) => 'Moved to $name',
    },
    close: false,
  );
  if (outcome case PersonDone(:final id)) container.read(recentPicksProvider.notifier).picked(id);
  return outcome;
}
