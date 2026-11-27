// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/section_header.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';

sealed class PersonTarget {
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

/// The picker for [face], leaving out [exclude];
/// [now] is who the face is now, when named; [message] says what is asked about. It sits low
/// and dims the page only a little, so the face ringed above stays in view. The pick, or null
/// when the user cancelled.
Future<PersonTarget?> pickPerson(
  BuildContext context, {
  required Face face,
  String? now,
  String? message,
  Set<String> exclude = const {},
}) => showDialog<PersonTarget>(
  context: context,
  barrierColor: context.palette.shade,
  builder: (_) => _Picker(face: face, now: now, message: message, exclude: exclude),
);

class _Picker extends ConsumerStatefulWidget {
  const _Picker({required this.face, required this.now, required this.message, required this.exclude});

  final Face face;
  final String? now;
  final String? message;
  final Set<String> exclude;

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
      alignment: Alignment.bottomCenter,
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * 0.55),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.xl, Space.xl, Space.xl, Space.s),
              child: Column(
                spacing: Space.m,
                children: [
                  Row(
                    spacing: Space.m,
                    children: [
                      PersonFace(face: widget.face, size: 56),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              widget.now == null ? 'Who is this?' : 'Who is this instead?',
                              style: Theme.of(context).textTheme.titleLarge,
                            ),
                            if (widget.now case final now?) Text('Now: $now', style: context.textStyles.muted),
                          ],
                        ),
                      ),
                    ],
                  ),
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
    ];
  }

  Widget _row(Person p) => ListTile(
    contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
    leading: PersonFace(face: p.cover, size: 40),
    title: Text(p.name!),
    onTap: () => Navigator.pop(context, PickedPerson(p)),
  );
}
