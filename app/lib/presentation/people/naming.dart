// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Names [person] from the naming dialog; an empty name takes
/// the name away, and a refused one opens the dialog again with what was typed.
Future<void> namePerson(BuildContext context, Person person) async {
  final named = namedPeople(context, except: person.id);
  var initial = person.name ?? '';
  String? error;
  while (true) {
    final name = await askPersonName(context, named, initial: initial, error: error);
    if (name == null || !context.mounted) return;
    if (await giveName(context, person, name) is! PersonBadName || !context.mounted) return;
    initial = name;
    error = badName;
  }
}

/// Gives [person] [name] through [changePerson], [close] as there. A name another person
/// has asks first, "Is this the same person as Ravi?": Merge makes them one, into Ravi;
/// Keep apart names this one anyway. Null when the user dismissed the question.
Future<PersonOutcome?> giveName(BuildContext context, Person person, String name, {bool close = true}) async {
  final people = ProviderScope.containerOf(context, listen: false).read(peopleClientProvider);
  if (name.isNotEmpty && name != person.name) {
    if (_named(namedPeople(context, except: person.id), name) case final same?) {
      final merge = await _askSamePerson(context, same);
      if (merge == null || !context.mounted) return null;
      if (merge) return mergePeople(context, person: person.id, into: same.id, others: [person.id], close: close);
    }
  }
  return changePerson(context, people.rename(person.id, name), person: person.id, close: close);
}

/// The named people shown now, but for [except]: whose names naming suggests.
List<Person> namedPeople(BuildContext context, {String? except}) => [
  for (final p in ProviderScope.containerOf(context, listen: false).read(namedPeopleProvider))
    if (p.id != except) p,
];

/// The picker's New person: asks a name, and a name one of [named] has picks them.
Future<PersonPick?> askNewPerson(BuildContext context, List<Person> named, {String initial = ''}) async {
  final name = await askPersonName(context, named, initial: initial, required: true);
  if (name == null) return null;
  return switch (_named(named, name)) {
    final same? => PickedPerson(same),
    null => NewPersonPick(name),
  };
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

/// Asks for a person's name, suggesting the names in [named] as the user types; the
/// trimmed name, empty to take a name away unless [required], or null when cancelled.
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

/// A person's name field, suggesting the names in [named] that start with what is typed
/// until it is one of them; tapping one fills it in.
class NameField extends StatelessWidget {
  const NameField({
    super.key,
    required this.controller,
    required this.named,
    required this.onSubmitted,
    this.errorText,
    this.autofocus = true,
  });

  final TextEditingController controller;
  final List<Person> named;
  final VoidCallback onSubmitted;
  final String? errorText;
  final bool autofocus;

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: controller,
    builder: (context, _) {
      final typed = controller.text.trim().toLowerCase();
      final suggested = typed.isEmpty
          ? const <Person>[]
          : [
              for (final p in named)
                if (p.name!.toLowerCase().startsWith(typed) && p.name!.toLowerCase() != typed) p,
            ].take(3);
      return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          TextField(
            controller: controller,
            autofocus: autofocus,
            maxLength: 100,
            textCapitalization: TextCapitalization.words,
            decoration: InputDecoration(labelText: 'Name', errorText: errorText),
            onSubmitted: (_) => onSubmitted(),
          ),
          for (final p in suggested)
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: PersonFace(face: p.cover, size: IconSizes.regular + Space.s),
              title: Text(p.name!),
              trailing: Text(formatCount(p.photos), style: context.textStyles.muted),
              onTap: () => controller.value = TextEditingValue(
                text: p.name!,
                selection: TextSelection.collapsed(offset: p.name!.length),
              ),
            ),
        ],
      );
    },
  );
}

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
