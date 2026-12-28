// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Says [done] with Undo even if [context]'s page went meanwhile. Returns once People shows the
/// change, so a page closed then uncovers it; Review keeps its own questions and doesn't wait.
Future<PersonOutcome> changePerson(
  BuildContext context,
  People people,
  FutureOr<PersonOutcome> change, {
  String? done,
  FutureOr<void> Function()? Function(PersonDone outcome)? undo,
  bool close = true,
  bool untilShown = true,
  void Function()? written,
}) async {
  final overlay = Overlay.of(context, rootOverlay: true);
  final l10n = context.l10n;
  final outcome = await change;
  switch (outcome) {
    case PersonDone():
      written?.call();
      if (untilShown) await people.showing(outcome);
      if (done != null) {
        final action = undo != null
            ? undo(outcome)
            : switch (outcome.undo) {
                final handle? => () => people.undo(handle),
                null => null,
              };
        showToastOver(
          overlay,
          done,
          kind: ToastKind.success,
          action: action == null
              ? null
              : (l10n.commonUndo, () => unawaited(Future.sync(action).then((_) => written?.call()))),
        );
      }
    case PersonNotFound():
      showToastOver(overlay, l10n.peopleNotFound, kind: ToastKind.error);
      if (close && context.mounted) context.pop();
    case PersonBadName():
      showToastOver(overlay, l10n.peopleBadName, kind: ToastKind.error);
  }
  return outcome;
}

Future<PersonOutcome> mergePeople(
  BuildContext context,
  WidgetRef ref, {
  required String into,
  required List<String> others,
  bool close = true,
}) {
  final people = ref.read(peopleProvider.notifier);
  return changePerson(context, people, people.merge(into, others), done: context.l10n.peopleMerged, close: close);
}

Future<PersonOutcome> hidePerson(BuildContext context, WidgetRef ref, Person person, {bool close = true}) {
  final people = ref.read(peopleProvider.notifier);
  return changePerson(
    context,
    people,
    people.setHidden(person.id, hidden: true),
    done: context.l10n.peopleHidden,
    undo: (outcome) =>
        () => people.setHidden(outcome.id, hidden: false),
    close: close,
  );
}

Future<void> notThisPerson(BuildContext context, WidgetRef ref, String id, Set<String> itemIds) async {
  final people = ref.read(peopleProvider.notifier);
  final person = ref.read(personProvider(id));
  // The selection that started this goes once its photos leave the grid: carry on over the page.
  context = ModalRoute.of(context)!.subtreeContext!;
  if (person == null) return;
  // Asked before they leave: afterwards they are no one's, or another group's.
  final faces = [
    for (final inItem in await Future.wait(itemIds.map(people.facesIn)))
      for (final f in inItem)
        if (f.personId == person.id) f.face,
  ];
  if (!context.mounted) return;
  final outcome = await changePerson(context, people, people.removeItems(person.id, itemIds));
  if (outcome is! PersonDone || !context.mounted) return;
  final n = itemIds.length;
  final pick = faces.isEmpty
      ? null
      : await pickPerson(
          context,
          face: faces.first,
          message: context.l10n.peopleNotTheirPhotos(n, called(context.l10n, person)),
          exclude: {person.id},
        );
  if (!context.mounted) return;
  if (pick != null) {
    await _moveFaces(context, people, faces, pick);
  } else {
    showToast(context, context.l10n.peopleRemovedPhotos(n));
  }
}

/// The face of person [id] in photo [itemId]; null when it is gone from there.
Future<Face?> faceOf(WidgetRef ref, String id, String itemId) async {
  final people = ref.read(peopleProvider.notifier);
  final person = people.person(id)?.id;
  return [
    for (final f in await people.facesIn(itemId))
      if (f.personId == person) f.face,
  ].firstOrNull;
}

/// Makes the face of person [id] in photo [itemId] their cover, with Undo.
Future<void> usePhotoAsCover(BuildContext context, WidgetRef ref, String id, String itemId) async {
  final people = ref.read(peopleProvider.notifier);
  final done = context.l10n.peopleCoverChanged;
  final face = await faceOf(ref, id, itemId);
  if (face == null || !context.mounted) return;
  await changePerson(context, people, people.setCover(id, face), done: done, close: false);
}

void openFace(BuildContext context, WidgetRef ref, FaceInItem f) {
  final id = f.personId;
  final person = id == null ? null : ref.read(personProvider(id));
  if (person != null) unawaited(context.push(Routes.person(person.id)));
}

/// Leaves out the people who hold another of [faces]: two faces in one photo are two people.
Future<void> pickWhoIs(BuildContext context, WidgetRef ref, FaceInItem f, List<FaceInItem> faces) async {
  final people = ref.read(peopleProvider.notifier);
  final pick = await pickPerson(
    context,
    face: f.face,
    now: f.name,
    exclude: {for (final other in faces) ?other.personId},
  );
  if (pick != null && context.mounted) await _nameFace(context, people, f, pick);
}

Future<void> removeFace(BuildContext context, WidgetRef ref, FaceInItem f) async {
  final people = ref.read(peopleProvider.notifier);
  void written() => people.facesChanged(f.face.itemId);
  final (name, person) = (f.name, f.personId);
  if (name == null || person == null) {
    final overlay = Overlay.of(context, rootOverlay: true);
    final l10n = context.l10n;
    await people.ignoreFace(f.face, ignored: true);
    written();
    showToastOver(
      overlay,
      l10n.peopleRemoved,
      action: (l10n.commonUndo, () => unawaited(people.ignoreFace(f.face, ignored: false).then((_) => written()))),
    );
    return;
  }
  await changePerson(
    context,
    people,
    people.answer(person, yes: const [], no: [f.face]),
    done: context.l10n.peopleRemovedFrom(name),
    close: false,
    written: written,
  );
}

Future<PersonOutcome?> _nameFace(BuildContext context, People people, FaceInItem f, PersonTarget pick) {
  final group = f.personId;
  void written() => people.facesChanged(f.face.itemId);
  if (group == null || f.name != null) return _moveFaces(context, people, [f.face], pick, written: written);
  return _nameGroup(context, people, group, pick, written: written);
}

/// Null when the owner dismissed the question and nothing changed.
Future<PersonOutcome?> nameGroup(BuildContext context, WidgetRef ref, String group, PersonTarget pick) =>
    _nameGroup(context, ref.read(peopleProvider.notifier), group, pick);

/// Asked when naming someone with a name another person has: that is more often one person whose
/// faces were grouped twice than two people (Google Photos and Apple Photos ask too). True merges,
/// false keeps both; null when dismissed, which names nobody.
Future<bool?> askSamePerson(BuildContext context, String name) => askEither(
  context,
  title: context.l10n.peopleSamePersonAs(name),
  message: context.l10n.peopleSameNameMessage(name),
  action: context.l10n.peopleMerge,
  cancelLabel: context.l10n.peopleDifferentPeople,
);

Future<PersonOutcome?> _nameGroup(
  BuildContext context,
  People people,
  String group,
  PersonTarget pick, {
  void Function()? written,
}) async {
  final photos = people.person(group)?.photos;
  final l10n = context.l10n;
  if (pick case NewPersonPick(name: final typed)) {
    if (people.namesake(group, typed) case final same?) {
      switch (await askSamePerson(context, typed)) {
        case null:
          return null;
        case true:
          pick = PickedPerson(same);
        case false:
          break;
      }
      if (!context.mounted) return null;
    }
  }
  final (name, change) = switch (pick) {
    PickedPerson(:final person) => (called(l10n, person), people.merge(person.id, [group])),
    NewPersonPick(name: final typed) => (typed, people.rename(group, typed)),
  };
  return changePerson(
    context,
    people,
    change,
    done: photos == null ? l10n.peopleNamed(name) : l10n.peopleNamedWithPhotos(name, photos),
    written: written,
    close: false,
  );
}

Future<PersonOutcome> _moveFaces(
  BuildContext context,
  People people,
  List<Face> faces,
  PersonTarget pick, {
  void Function()? written,
}) => changePerson(
  context,
  people,
  switch (pick) {
    PickedPerson(:final person) => people.decide(person.id, faces, confirmed: true),
    NewPersonPick(:final name) => people.newPerson(faces, name),
  },
  done: switch (pick) {
    PickedPerson(:final person) => context.l10n.peopleMovedTo(called(context.l10n, person)),
    NewPersonPick(:final name) => context.l10n.peopleMovedTo(name),
  },
  close: false,
  written: written,
);
