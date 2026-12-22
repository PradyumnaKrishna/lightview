// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/section_header.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'name_suggestions.dart';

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

/// Null when the user cancelled or didn't know.
Future<PersonTarget?> pickPerson(
  BuildContext context, {
  required Face face,
  String? now,
  String? message,
  Set<String> exclude = const {},
  VoidCallback? onDontKnow,
}) => showDialog<PersonTarget>(
  context: context,
  barrierColor: context.palette.shade,
  builder: (_) => _Picker(face: face, now: now, message: message, exclude: exclude, onDontKnow: onDontKnow),
);

class _Picker extends ConsumerStatefulWidget {
  const _Picker({
    required this.face,
    required this.now,
    required this.message,
    required this.exclude,
    required this.onDontKnow,
  });

  final Face face;
  final String? now;
  final String? message;
  final Set<String> exclude;
  final VoidCallback? onDontKnow;

  @override
  ConsumerState<_Picker> createState() => _PickerState();
}

class _PickerState extends ConsumerState<_Picker> {
  final _search = TextEditingController();
  final _scroll = ScrollController();
  late final Future<List<String>> _looksLike = ref.read(peopleProvider.notifier).candidates(widget.face);

  @override
  void dispose() {
    _search.dispose();
    _scroll.dispose();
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
        constraints: BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * 0.7),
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
                      PersonFace(face: widget.face, size: FaceSizes.tile),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              widget.now == null ? context.l10n.peopleWhoIsThis : context.l10n.peopleWhoIsThisInstead,
                              style: Theme.of(context).textTheme.titleLarge,
                            ),
                            if (widget.now case final now?)
                              Text(context.l10n.peopleNow(now), style: context.textStyles.muted),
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
                    onChanged: (_) {
                      if (_scroll.hasClients) _scroll.jumpTo(0);
                    },
                    decoration: InputDecoration(
                      prefixIcon: const Icon(Icons.search),
                      hintText: context.l10n.peopleSearchOrTypeName,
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
                  builder: (context, looksLike) => ListView(
                    controller: _scroll,
                    shrinkWrap: true,
                    children: _rows(named, everyone, looksLike.data ?? const []),
                  ),
                ),
              ),
            ),
            const Divider(height: 1),
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.xl, 0, Space.xl, Space.s),
              child: Row(
                children: [
                  if (widget.onDontKnow case final dontKnow?)
                    AppButton(
                      emphasis: ButtonEmphasis.plain,
                      icon: Icons.visibility_off_outlined,
                      label: context.l10n.peopleDontKnow,
                      onPressed: () {
                        Navigator.pop(context);
                        dontKnow();
                      },
                    ),
                  const Spacer(),
                  AppButton(
                    emphasis: ButtonEmphasis.plain,
                    label: MaterialLocalizations.of(context).cancelButtonLabel,
                    onPressed: () => Navigator.pop(context),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  List<Widget> _rows(Map<String, Person> named, List<Person> everyone, List<String> looksLike) {
    final typed = _search.text.trim();
    final suggestions = NameSuggestions(
      key: const ValueKey('name_suggestions'),
      typed: typed,
      exclude: widget.exclude,
      onPerson: (p) => Navigator.pop(context, PickedPerson(p)),
      onContact: (n) => Navigator.pop(context, NewPersonPick(n)),
    );
    if (typed.isNotEmpty) {
      final taken = {for (final p in everyone) p.name!.toLowerCase()};
      return [
        suggestions,
        if (!taken.contains(typed.toLowerCase()))
          nameRow(
            leading: nameRowIcon(Icons.person_add_alt),
            title: context.l10n.peopleNewPerson(typed),
            onTap: () => Navigator.pop(context, NewPersonPick(typed)),
          ),
      ];
    }
    final closest = [for (final id in looksLike) ?named[id]];
    return [
      if (closest.isNotEmpty) ...[
        SectionHeader(
          context.l10n.peopleLooksLike,
          padding: const EdgeInsets.fromLTRB(Space.xl, Space.s, Space.xl, Space.xs),
        ),
        for (final p in closest)
          nameRow(
            leading: PersonFace(face: p.cover, size: FaceSizes.row),
            title: p.name!,
            onTap: () => Navigator.pop(context, PickedPerson(p)),
          ),
      ],
      suggestions,
    ];
  }
}
