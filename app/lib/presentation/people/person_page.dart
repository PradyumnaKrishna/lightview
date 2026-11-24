// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../library/item_grid_page.dart';
import 'people_actions.dart';
import 'people_gate.dart';
import 'people_text.dart';
import 'person_face.dart';

/// A person: their face, name and photo count, the chips Rename ·
/// Merge · Hide · Review · Split, and their photos in the timeline's grid, whose selection
/// offers "Not Asha". When a change makes the group a person with a new ID, the page
/// is replaced by theirs.
class PersonPage extends ConsumerWidget {
  const PersonPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) => switch (_person(ref)) {
    final person? => ItemGridPage(
      scope: personScope(id),
      title: '',
      emptyTitle: 'No photos',
      header: _Header(person: person),
      actions: [
        PopupMenuButton<_Action>(
          onSelected: (action) => _act(context, ref, person, action),
          itemBuilder: (_) => const [
            PopupMenuItem(value: _Action.cover, child: Text('Choose cover')),
            PopupMenuItem(value: _Action.merge, child: Text('Merge with…')),
            PopupMenuItem(value: _Action.hide, child: Text('Hide')),
            PopupMenuItem(value: _Action.split, child: Text('Split…')),
            PopupMenuItem(value: _Action.remove, child: Text('Remove photos')),
          ],
        ),
      ],
    ),
    // Off, loading, failed, or no such person now.
    null => Scaffold(
      appBar: AppBar(),
      body: PeopleGate(
        builder: (_, _) => const StateView.empty(icon: Icons.person_off_outlined, title: personNotFound),
      ),
    ),
  };

  Person? _person(WidgetRef ref) =>
      ref.watch(peopleProvider.select((v) => v.value?.where((p) => p.id == id).firstOrNull));

  Future<void> _act(BuildContext context, WidgetRef ref, Person person, _Action action) async {
    switch (action) {
      case _Action.cover:
        await _openAndFollow(context, id, Routes.personCover(id));
      case _Action.merge:
        await _openAndFollow(context, id, Routes.mergeWith(id));
      case _Action.hide:
        await hidePerson(context, ref, person);
      case _Action.split:
        await _openAndFollow(context, id, Routes.splitPerson(id));
      case _Action.remove:
        // The grid's own selection does it: a long press starts it, and it offers "Not …".
        showToast(context, 'Select the photos that aren\'t ${person.name ?? 'this person'}');
    }
  }
}

enum _Action { cover, merge, hide, split, remove }

/// Opens [location], a page over person [id]'s that pops the person's ID after a change,
/// and moves to that ID when it changed.
Future<void> _openAndFollow(BuildContext context, String id, String location) async {
  final now = await context.push<String>(location);
  if (now != null && context.mounted) followOutcome(context, id, PersonDone(now));
}

/// Hides [person]: back to People, with "Hidden" and Undo.
Future<void> hidePerson(BuildContext context, WidgetRef ref, Person person) async {
  final people = ref.read(peopleClientProvider);
  final outcome = await people.setHidden(person.id, true);
  if (!context.mounted) return;
  switch (outcome) {
    case PersonDone(:final id):
      showToast(context, 'Hidden', kind: ToastKind.success, action: ('Undo', () => people.setHidden(id, false)));
      context.pop();
    case PersonNotFound() || PersonBadName():
      followOutcome(context, person.id, outcome);
  }
}

class _Header extends ConsumerWidget {
  const _Header({required this.person});

  final Person person;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    final name = person.name;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          Row(
            spacing: Space.l,
            children: [
              PersonFace(face: person.cover, size: 72),
              Expanded(
                child: InkWell(
                  borderRadius: BorderRadius.circular(Radii.s),
                  onTap: () => namePerson(context, ref, person),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name ?? 'Add a name',
                        style: name == null ? text.headlineSmall?.merge(context.textStyles.muted) : text.headlineSmall,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      Text(photosText(person.photos), style: text.bodyMedium?.merge(context.textStyles.muted)),
                    ],
                  ),
                ),
              ),
            ],
          ),
          Wrap(
            spacing: Space.s,
            runSpacing: Space.s,
            children: [
              ActionChip(
                avatar: const Icon(Icons.edit_outlined, size: IconSizes.small),
                label: Text(name == null ? 'Add a name' : 'Rename'),
                onPressed: () => namePerson(context, ref, person),
              ),
              ActionChip(
                avatar: const Icon(Icons.call_merge, size: IconSizes.small),
                label: const Text('Merge'),
                onPressed: () => _openAndFollow(context, person.id, Routes.mergeWith(person.id)),
              ),
              ActionChip(
                avatar: const Icon(Icons.visibility_off_outlined, size: IconSizes.small),
                label: const Text('Hide'),
                onPressed: () => hidePerson(context, ref, person),
              ),
              ActionChip(
                avatar: const Icon(Icons.fact_check_outlined, size: IconSizes.small),
                label: const Text('Review'),
                onPressed: () => _openAndFollow(context, person.id, Routes.reviewPerson(person.id)),
              ),
              ActionChip(
                avatar: const Icon(Icons.call_split, size: IconSizes.small),
                label: const Text('Split'),
                onPressed: () => _openAndFollow(context, person.id, Routes.splitPerson(person.id)),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
