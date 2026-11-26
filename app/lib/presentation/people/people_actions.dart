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
/// is said instead, and [context]'s page closes when [close]; a name refused is said too.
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
      showToast(context, 'Names are 1 to 100 characters', kind: ToastKind.error);
  }
  return outcome;
}

/// Merges [others] into [into] ([PeopleClient.merge]), with "Merged" and Undo; the page on
/// [person] (by default [into]) follows.
Future<PersonOutcome> mergePeople(
  BuildContext context, {
  required String into,
  required List<String> others,
  String? person,
  bool close = true,
}) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(
    context,
    people.merge(into, others),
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
          message: n == 1 ? '1 photo isn\'t ${called(person)}.' : '${formatCount(n)} photos aren\'t ${called(person)}.',
          exclude: {person.id},
        );
  if (!context.mounted) return;
  if (pick is PersonTarget) {
    await moveFaces(context, faces, pick);
  } else {
    showToast(context, n == 1 ? 'Removed 1 photo' : 'Removed ${formatCount(n)} photos');
  }
}

/// Makes [faces] the person the user [pick]ed, for good: a person, or a new one with the
/// name typed. Says where they went.
Future<PersonOutcome> moveFaces(BuildContext context, List<Face> faces, PersonTarget pick) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(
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
}
