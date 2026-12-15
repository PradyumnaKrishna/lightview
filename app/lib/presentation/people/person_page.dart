// SPDX-License-Identifier: GPL-3.0-or-later

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/editable_title.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/overflow_menu.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../library/item_grid_page.dart';
import 'name_suggestions.dart';
import 'people_actions.dart';
import 'people_gate.dart';

class PersonPage extends ConsumerWidget {
  const PersonPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return switch (ref.watch(personProvider(id))) {
      final person? => ItemGridPage(
        // The page's ID, not the person's: the engine's scope follows a move, so the grid keeps its photos.
        scope: PersonScope(id),
        title: '',
        emptyTitle: context.l10n.peopleNoPhotos,
        header: _Header(person: person),
        actions: [
          OverflowMenu(
            entries: [
              (
                icon: Icons.portrait_outlined,
                label: context.l10n.peopleChooseCover,
                onTap: () => context.push(Routes.personCover(person.id)),
              ),
            ],
          ),
        ],
      ),
      null => PageScaffold(
        title: '',
        body: PeopleGate(
          builder: (context, _) => StateView.empty(icon: Icons.person_off_outlined, title: context.l10n.peopleNotFound),
        ),
      ),
    };
  }
}

class _Header extends ConsumerWidget {
  const _Header({required this.person});

  final Person person;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          Row(
            spacing: Space.l,
            children: [
              PersonFace(face: person.cover, size: FaceSizes.header),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    EditableTitle(
                      value: person.name,
                      placeholder: context.l10n.peopleAddName,
                      style: text.headlineSmall,
                      onSave: (name) => _rename(context, ref, name),
                      below: (typed, use) => NameSuggestions(
                        typed: typed,
                        exclude: {person.id},
                        personSubtitle: context.l10n.peopleSamePersonMerge,
                        padding: Space.l,
                        onPerson: (same) => _merge(context, ref, same),
                        onContact: use,
                      ),
                    ),
                    Text(
                      context.l10n.peoplePhotos(person.photos),
                      style: text.bodyMedium?.merge(context.textStyles.muted),
                    ),
                  ],
                ),
              ),
            ],
          ),
          Wrap(
            spacing: Space.s,
            runSpacing: Space.s,
            children: [
              ActionChip(
                avatar: Icon(Icons.call_merge, size: IconSizes.small, color: context.palette.muted),
                label: Text(context.l10n.peopleMerge),
                onPressed: () => context.push(Routes.mergeWith(person.id)),
              ),
              ActionChip(
                avatar: Icon(Icons.visibility_off_outlined, size: IconSizes.small, color: context.palette.muted),
                label: Text(context.l10n.commonHide),
                onPressed: () async {
                  if (await hidePerson(context, ref, person) is PersonDone && context.mounted) context.pop();
                },
              ),
              ActionChip(
                avatar: Icon(Icons.fact_check_outlined, size: IconSizes.small, color: context.palette.muted),
                label: Text(context.l10n.peopleReview),
                onPressed: () => context.push(Routes.reviewPerson(person.id)),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Future<void> _rename(BuildContext context, WidgetRef ref, String name) async {
    final people = ref.read(peopleProvider.notifier);
    if (people.namesake(person.id, name) case final same?) {
      final merge = await askSamePerson(context, name);
      if (merge == null || !context.mounted) return;
      if (merge) return _merge(context, ref, same);
    }
    await changePerson(
      context,
      people,
      people.rename(person.id, name),
      done: name.isEmpty ? context.l10n.peopleNameRemoved : context.l10n.peopleNamed(name),
    );
  }

  void _merge(BuildContext context, WidgetRef ref, Person same) =>
      mergePeople(context, ref, into: same.id, others: [person.id]);
}
