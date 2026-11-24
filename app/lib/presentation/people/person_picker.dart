// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/section_header.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_actions.dart';
import 'person_face.dart';

/// Who the user picked in the picker: someone named, or a new person.
sealed class PersonPick {
  const PersonPick();
}

/// A named person.
final class PickedPerson extends PersonPick {
  const PickedPerson(this.person);
  final Person person;
}

/// Someone new, to be made with [name] (1 to 100 characters, trimmed, no one else's).
final class NewPersonPick extends PersonPick {
  const NewPersonPick(this.name);
  final String name;
}

/// The picker: [face], then Looks like (the people it
/// is closest to, best first), a search over named people's names, Recent picks (kept on the
/// phone), and New person last, which asks a name (a name someone has picks them). Groups nobody
/// named, hidden people and [exclude] don't appear. [message] says what is asked about; with
/// [skip], the way out is Skip rather than Cancel. The pick, or null when skipped.
Future<PersonPick?> pickPerson(
  BuildContext context, {
  required Face face,
  String title = 'Who is this?',
  String? message,
  Set<String> exclude = const {},
  bool skip = false,
}) => showDialog<PersonPick>(
  context: context,
  builder: (_) => _Picker(face: face, title: title, message: message, exclude: exclude, skip: skip),
);

class _Picker extends ConsumerStatefulWidget {
  const _Picker({
    required this.face,
    required this.title,
    required this.message,
    required this.exclude,
    required this.skip,
  });

  final Face face;
  final String title;
  final String? message;
  final Set<String> exclude;
  final bool skip;

  @override
  ConsumerState<_Picker> createState() => _PickerState();
}

class _PickerState extends ConsumerState<_Picker> {
  final _search = TextEditingController();
  late final Future<List<String>> _looksLike = ref.read(peopleClientProvider).candidates(widget.face);

  @override
  void dispose() {
    _search.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final named = {
      for (final p in ref.watch(peopleProvider).value ?? const <Person>[])
        if (p.name != null && !p.hidden && !widget.exclude.contains(p.id)) p.id: p,
    };
    final text = Theme.of(context).textTheme;
    return Dialog(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxHeight: 640),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.xl, Space.xl, Space.xl, Space.s),
              child: Column(
                spacing: Space.m,
                children: [
                  Text(widget.title, style: text.headlineSmall),
                  PersonFace(face: widget.face, size: 72),
                  if (widget.message case final message?) Text(message, style: context.textStyles.muted),
                  TextField(
                    controller: _search,
                    textCapitalization: TextCapitalization.words,
                    decoration: const InputDecoration(prefixIcon: Icon(Icons.search), hintText: 'Search names'),
                  ),
                ],
              ),
            ),
            Flexible(
              child: ListenableBuilder(
                listenable: _search,
                builder: (context, _) => FutureBuilder(
                  future: _looksLike,
                  builder: (context, looksLike) =>
                      ListView(shrinkWrap: true, children: _rows(context, named, looksLike.data ?? const [])),
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.xl, 0, Space.xl, Space.l),
              child: Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => Navigator.pop(context),
                  child: Text(widget.skip ? 'Skip' : MaterialLocalizations.of(context).cancelButtonLabel),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  List<Widget> _rows(BuildContext context, Map<String, Person> named, List<String> looksLike) {
    final typed = _search.text.trim().toLowerCase();
    final newPerson = ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
      leading: const SizedBox.square(dimension: 40, child: Icon(Icons.person_add_alt)),
      title: const Text('New person'),
      onTap: _newPerson,
    );
    if (typed.isNotEmpty) {
      final found = [
        for (final p in named.values)
          if (p.name!.toLowerCase().contains(typed)) p,
      ];
      return [
        for (final p in found) _row(p),
        if (found.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.xl, vertical: Space.s),
            child: Text('No one by that name', style: context.textStyles.muted),
          ),
        newPerson,
      ];
    }
    final closest = [for (final id in looksLike) ?named[id]];
    final shown = {for (final p in closest) p.id};
    final recent = [
      for (final id in ref.watch(recentPicksProvider))
        if (named[id] case final p? when !shown.contains(id)) p,
    ];
    return [
      if (closest.isNotEmpty) ...[const SectionHeader('Looks like'), for (final p in closest) _row(p)],
      if (recent.isNotEmpty) ...[const SectionHeader('Recent'), for (final p in recent) _row(p)],
      newPerson,
    ];
  }

  Widget _row(Person p) => ListTile(
    contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
    leading: PersonFace(face: p.cover, size: 40),
    title: Text(p.name!),
    onTap: () => Navigator.pop(context, PickedPerson(p)),
  );

  Future<void> _newPerson() async {
    final named = namedPeople(ref);
    final name = await askPersonName(context, named, initial: _search.text.trim(), required: true);
    if (name == null || !mounted) return;
    final same = named.where((p) => p.name!.toLowerCase() == name.toLowerCase()).firstOrNull;
    Navigator.pop(context, same == null ? NewPersonPick(name) : PickedPerson(same));
  }
}
