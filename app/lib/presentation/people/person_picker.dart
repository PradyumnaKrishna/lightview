// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/section_header.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';

/// What the user chose in the picker.
sealed class PersonPick {
  const PersonPick();
}

/// A choice that puts the face with a person: [PickedPerson] or [NewPersonPick].
sealed class PersonTarget extends PersonPick {
  const PersonTarget();
}

final class PickedPerson extends PersonTarget {
  const PickedPerson(this.person);
  final Person person;
}

/// [name] is 1 to 100 characters, trimmed, and no one else's.
final class NewPersonPick extends PersonTarget {
  const NewPersonPick(this.name);
  final String name;
}

/// A last line the caller gave the picker, "Not a face": the caller tells it from its others
/// by identity.
final class OtherPick extends PersonPick {
  OtherPick(this.label, {this.danger = false});

  final String label;

  /// Whether it removes something, which shows it in the danger colour.
  final bool danger;
}

/// The picker for [face], leaving out [exclude];
/// [message] says what is asked about, and [lastLines] close the list while the field is
/// empty. The pick, or null when the user cancelled.
Future<PersonPick?> pickPerson(
  BuildContext context, {
  required Face face,
  String? message,
  Set<String> exclude = const {},
  List<OtherPick> lastLines = const [],
}) => showDialog<PersonPick>(
  context: context,
  builder: (_) => _Picker(face: face, message: message, exclude: exclude, lastLines: lastLines),
);

class _Picker extends ConsumerStatefulWidget {
  const _Picker({required this.face, required this.message, required this.exclude, required this.lastLines});

  final Face face;
  final String? message;
  final Set<String> exclude;
  final List<OtherPick> lastLines;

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
    final everyone = ref.watch(namedPeopleProvider);
    final named = {
      for (final p in everyone)
        if (!widget.exclude.contains(p.id)) p.id: p,
    };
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
                  Text('Who is this?', style: Theme.of(context).textTheme.headlineSmall),
                  PersonFace(face: widget.face, size: 72),
                  if (widget.message case final message?) Text(message, style: context.textStyles.muted),
                  TextField(
                    controller: _search,
                    maxLength: 100,
                    textCapitalization: TextCapitalization.words,
                    decoration: const InputDecoration(
                      prefixIcon: Icon(Icons.search),
                      hintText: 'Search or type a name',
                      counterText: '',
                    ),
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
                      ListView(shrinkWrap: true, children: _rows(context, named, everyone, looksLike.data ?? const [])),
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.xl, 0, Space.xl, Space.l),
              child: Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => Navigator.pop(context),
                  child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  List<Widget> _rows(BuildContext context, Map<String, Person> named, List<Person> everyone, List<String> looksLike) {
    final typed = _search.text.trim();
    if (typed.isNotEmpty) {
      final words = typed.toLowerCase();
      return [
        for (final p in named.values)
          if (p.name!.toLowerCase().contains(words)) _row(p),
        // Not when someone has this name already, the person the face is leaving included.
        if (!everyone.any((p) => p.name!.toLowerCase() == words))
          ListTile(
            contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
            leading: const SizedBox.square(dimension: 40, child: Icon(Icons.person_add_alt)),
            title: Text('New person "$typed"'),
            onTap: () => Navigator.pop(context, NewPersonPick(typed)),
          ),
      ];
    }
    final closest = [for (final id in looksLike) ?named[id]];
    return [
      if (closest.isNotEmpty) ...[const SectionHeader('Looks like'), for (final p in closest) _row(p)],
      for (final line in widget.lastLines)
        ListTile(
          contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
          title: Text(line.label, style: line.danger ? context.textStyles.danger : null),
          onTap: () => Navigator.pop(context, line),
        ),
    ];
  }

  Widget _row(Person p) => ListTile(
    contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
    leading: PersonFace(face: p.cover, size: 40),
    title: Text(p.name!),
    onTap: () => Navigator.pop(context, PickedPerson(p)),
  );
}
