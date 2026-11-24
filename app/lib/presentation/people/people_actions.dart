// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import 'name_field.dart';
import 'people_text.dart';
import 'person_face.dart';
import 'person_picker.dart';

/// Follows [outcome] of a change to person [id], whose page [context] is on: a group the
/// user changed becomes a person with a new ID, so the page moves to it; a person gone
/// is said in a toast, and the page closes. True when the change was made.
bool followOutcome(BuildContext context, String id, PersonOutcome outcome) {
  switch (outcome) {
    case PersonDone(id: final now):
      if (now != id) context.replace(Routes.person(now));
      return true;
    case PersonNotFound():
      showToast(context, personNotFound, kind: ToastKind.error);
      context.pop();
      return false;
    case PersonBadName():
      showToast(context, _badName, kind: ToastKind.error);
      return false;
  }
}

/// Names [person]: the naming dialog, then [giveName]. An
/// empty name takes the name away. The page [context] is on follows the outcome
/// ([followOutcome]); a refused name opens the dialog again with what was typed.
Future<void> namePerson(BuildContext context, WidgetRef ref, Person person) async {
  var initial = person.name ?? '';
  String? error;
  while (true) {
    final name = await askPersonName(
      context,
      namedPeople(ref, except: person.id),
      initial: initial,
      error: error,
    );
    if (name == null || !context.mounted) return;
    final outcome = await giveName(context, ref, person, name);
    if (outcome == null || !context.mounted) return;
    if (outcome is PersonBadName) {
      initial = name;
      error = _badName;
      continue;
    }
    followOutcome(context, person.id, outcome);
    return;
  }
}

/// Gives [person] [name]. A name another person already has asks first, "Is this the same
/// person as Ravi?": Merge makes them one (into that person, with "Merged" and Undo), Keep
/// apart names this one anyway. The outcome for the person the name now belongs to, or null
/// when the user dismissed the question.
Future<PersonOutcome?> giveName(BuildContext context, WidgetRef ref, Person person, String name) async {
  if (name.isNotEmpty && name != person.name) {
    if (_named(namedPeople(ref, except: person.id), name) case final same?) {
      final merge = await _askSamePerson(context, same);
      if (merge == null || !context.mounted) return null;
      if (merge) return mergePeople(context, ref, into: same.id, others: [person.id]);
    }
  }
  return ref.read(peopleClientProvider).rename(person.id, name);
}

/// The named people shown now, but for [except]: whose names the naming field suggests.
List<Person> namedPeople(WidgetRef ref, {String? except}) => [
  for (final p in ref.read(peopleProvider).value ?? const <Person>[])
    if (p.id != except && !p.hidden && p.name != null) p,
];

/// Merges [others] into [into], named [name] unless it is empty ([PeopleClient.merge]), and
/// says "Merged" with Undo, for as long as the toast shows.
Future<PersonOutcome> mergePeople(
  BuildContext context,
  WidgetRef ref, {
  required String into,
  required List<String> others,
  String name = '',
}) async {
  final people = ref.read(peopleClientProvider);
  final outcome = await people.merge(into, others, name: name);
  if (!context.mounted) return outcome;
  switch (outcome) {
    case PersonDone(:final undo):
      showToast(
        context,
        'Merged',
        kind: ToastKind.success,
        action: undo == null ? null : ('Undo', () => people.undo(undo)),
      );
    case PersonNotFound():
      showToast(context, personNotFound, kind: ToastKind.error);
    case PersonBadName():
      break;
  }
  return outcome;
}

/// The name [people], about to be merged, keep as one: when they carry two or more different
/// names, the one the user chooses in "Which name to keep?", or null when dismissed; else
/// empty, which leaves it to the merge (the name they have, if any).
Future<String?> nameToKeep(BuildContext context, List<Person> people) async {
  final named = <String, Person>{};
  for (final p in people) {
    if (p.name case final name?) named.putIfAbsent(name, () => p);
  }
  if (named.length < 2) return '';
  return showDialog<String>(
    context: context,
    builder: (context) => AlertDialog(
      title: const Text('Which name to keep?'),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final MapEntry(key: name, value: p) in named.entries)
            ListTile(
              contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
              leading: PersonFace(face: p.cover, size: 40),
              title: Text(name),
              onTap: () => Navigator.pop(context, name),
            ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
        ),
      ],
    ),
  );
}

/// Says the faces of person [id] in items [itemIds] are not theirs, for good (a person
/// page's selection, "Not Asha"); then the picker asks "Who is it?", or Skip, and moves those
/// faces there. The page follows the outcome.
Future<void> notThisPerson(BuildContext context, WidgetRef ref, String id, Set<String> itemIds) async {
  final people = ref.read(peopleClientProvider);
  final person = ref.read(peopleProvider).value?.where((p) => p.id == id).firstOrNull;
  if (person == null) return;
  // Asked before they leave: afterwards they are no one's, or another group's.
  final faces = [
    for (final item in itemIds)
      for (final f in await people.facesIn(item))
        if (f.personId == person.id) f.face,
  ];
  final outcome = await people.removeItems(person.id, itemIds);
  if (!context.mounted || !followOutcome(context, person.id, outcome)) return;
  final removed = itemIds.length == 1 ? 'Removed 1 photo' : 'Removed ${formatCount(itemIds.length)} photos';
  final pick = faces.isEmpty
      ? null
      : await pickPerson(
          context,
          face: faces.first,
          title: 'Who is it?',
          message: itemIds.length == 1
              ? '1 photo isn\'t ${personName(person)}.'
              : '${formatCount(itemIds.length)} photos aren\'t ${personName(person)}.',
          exclude: {person.id},
          skip: true,
        );
  if (!context.mounted) return;
  if (pick == null) {
    showToast(context, removed);
  } else {
    await moveFaces(context, ref, faces, pick);
  }
}

/// Makes [faces] the person the user [pick]ed, for good: a person, or a new one with the
/// name typed. Says where they went in a toast, and remembers the pick for the picker's
/// Recent; the outcome for that person.
Future<PersonOutcome> moveFaces(BuildContext context, WidgetRef ref, List<Face> faces, PersonPick pick) async {
  final people = ref.read(peopleClientProvider);
  final (outcome, name) = switch (pick) {
    PickedPerson(:final person) => (await people.decide(person.id, faces, confirmed: true), personName(person)),
    NewPersonPick(:final name) => (await people.newPerson(faces, name), name),
  };
  if (outcome case PersonDone(:final id)) ref.read(recentPicksProvider.notifier).picked(id);
  if (context.mounted) {
    showToast(
      context,
      outcome is PersonDone ? 'Moved to $name' : personNotFound,
      kind: outcome is PersonDone ? ToastKind.success : ToastKind.error,
    );
  }
  return outcome;
}

/// Asks for a person's name, suggesting the names in [named] as the user types; the
/// trimmed name, empty to take a name away unless [required], or null when cancelled.
/// [error] shows under the field.
Future<String?> askPersonName(
  BuildContext context,
  List<Person> named, {
  String initial = '',
  String? error,
  bool required = false,
}) => showDialog<String>(
  context: context,
  builder: (_) => _NameDialog(named: named, initial: initial, error: error, required: required),
);

/// The person in [people] named [name], ignoring case.
Person? _named(List<Person> people, String name) =>
    people.where((p) => p.name?.toLowerCase() == name.toLowerCase()).firstOrNull;

/// "Is this the same person as Ravi?": true to merge, false to keep apart, null when dismissed.
Future<bool?> _askSamePerson(BuildContext context, Person same) => showDialog<bool>(
  context: context,
  builder: (context) => AlertDialog(
    icon: PersonFace(face: same.cover, size: 64),
    title: Text('Is this the same person as ${same.name}?'),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Keep apart')),
      FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Merge')),
    ],
  ),
);

const _badName = 'Names are 1 to 100 characters';

/// Owns its text controller, which must outlive the dialog's closing animation.
class _NameDialog extends StatefulWidget {
  const _NameDialog({required this.named, required this.initial, required this.error, required this.required});

  final List<Person> named;
  final String initial;
  final String? error;
  final bool required;

  @override
  State<_NameDialog> createState() => _NameDialogState();
}

class _NameDialogState extends State<_NameDialog> {
  late final _text = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    scrollable: true,
    title: const Text('Name this person'),
    content: NameField(controller: _text, named: widget.named, errorText: widget.error, onSubmitted: _save),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
      ),
      ListenableBuilder(
        listenable: _text,
        builder: (context, _) => FilledButton(
          onPressed: widget.required && _text.text.trim().isEmpty ? null : _save,
          child: const Text('Save'),
        ),
      ),
    ],
  );

  void _save() {
    final name = _text.text.trim();
    if (widget.required && name.isEmpty) return;
    Navigator.pop(context, name);
  }
}
