// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/viewer_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/toast.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Says [done] with Undo even if [context]'s page went meanwhile. Returns once People shows the
/// change, so a page closed then uncovers it; Review keeps its own questions and doesn't wait.
Future<PersonOutcome> changePerson(
  BuildContext context,
  FutureOr<PersonOutcome> change, {
  String? done,
  FutureOr<void> Function()? Function(PersonDone outcome)? undo,
  bool close = true,
  bool untilShown = true,
  void Function()? written,
}) async {
  final container = ProviderScope.containerOf(context, listen: false);
  final overlay = Overlay.of(context, rootOverlay: true);
  final l10n = context.l10n;
  final people = container.read(peopleClientProvider);
  final outcome = await change;
  switch (outcome) {
    case PersonDone():
      written?.call();
      if (untilShown) await peopleShowing(container, outcome);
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
  BuildContext context, {
  required String into,
  required List<String> others,
  bool close = true,
}) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(context, people.merge(into, others), done: context.l10n.peopleMerged, close: close);
}

Future<PersonOutcome> hidePerson(BuildContext context, Person person, {bool close = true}) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(
    context,
    people.setHidden(person.id, true),
    done: context.l10n.peopleHidden,
    undo: (outcome) =>
        () => people.setHidden(outcome.id, false),
    close: close,
  );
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
    for (final inItem in await Future.wait(itemIds.map(people.facesIn)))
      for (final f in inItem)
        if (f.personId == person.id) f.face,
  ];
  if (!context.mounted) return;
  final outcome = await changePerson(context, people.removeItems(person.id, itemIds));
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
    await _moveFaces(context, faces, pick);
  } else {
    showToast(context, context.l10n.peopleRemovedPhotos(n));
  }
}

void openFace(BuildContext context, FaceInItem f) {
  final id = f.personId;
  final person = id == null ? null : ProviderScope.containerOf(context, listen: false).read(personProvider(id));
  if (person != null) unawaited(context.push(Routes.person(person.id)));
}

/// Leaves out the people who hold another of [faces]: two faces in one photo are two people.
Future<void> pickWhoIs(BuildContext context, FaceInItem f, List<FaceInItem> faces) async {
  final pick = await pickPerson(
    context,
    face: f.face,
    now: f.name,
    exclude: {for (final other in faces) ?other.personId},
  );
  if (pick != null && context.mounted) await _nameFace(context, f, pick);
}

void Function() _photoOf(BuildContext context, FaceInItem f) {
  final container = ProviderScope.containerOf(context, listen: false);
  return () => readFacesAgain(container, f.face.itemId);
}

Future<void> removeFace(BuildContext context, FaceInItem f) async {
  final container = ProviderScope.containerOf(context, listen: false);
  final people = container.read(peopleClientProvider);
  final (name, person) = (f.name, f.personId);
  if (name == null || person == null) {
    final overlay = Overlay.of(context, rootOverlay: true);
    final l10n = context.l10n;
    final written = _photoOf(context, f);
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
    people.answer(person, yes: const [], no: [f.face]),
    done: context.l10n.peopleRemovedFrom(name),
    close: false,
    written: _photoOf(context, f),
  );
}

Future<PersonOutcome> _nameFace(BuildContext context, FaceInItem f, PersonTarget pick) {
  final group = f.personId;
  final written = _photoOf(context, f);
  if (group == null || f.name != null) return _moveFaces(context, [f.face], pick, written: written);
  return nameGroup(context, group, pick, written: written);
}

Future<PersonOutcome> nameGroup(BuildContext context, String group, PersonTarget pick, {void Function()? written}) {
  final container = ProviderScope.containerOf(context, listen: false);
  final people = container.read(peopleClientProvider);
  final photos = container.read(personProvider(group))?.photos;
  final l10n = context.l10n;
  final (name, change) = switch (pick) {
    PickedPerson(:final person) => (called(l10n, person), people.merge(person.id, [group])),
    NewPersonPick(name: final typed) => (typed, people.rename(group, typed)),
  };
  return changePerson(
    context,
    change,
    done: photos == null ? l10n.peopleNamed(name) : l10n.peopleNamedWithPhotos(name, photos),
    written: written,
    close: false,
  );
}

Future<PersonOutcome> _moveFaces(
  BuildContext context,
  List<Face> faces,
  PersonTarget pick, {
  void Function()? written,
}) {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  return changePerson(
    context,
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
}
