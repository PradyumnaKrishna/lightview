// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/editable_title.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../library/item_grid_page.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_gate.dart';
import 'people_text.dart';

/// A person: their face, name, chips and photos. Once a change moves
/// [id] (a group becoming a person), the page is replaced by the new ID's as soon as it is
/// on top again.
class PersonPage extends ConsumerStatefulWidget {
  const PersonPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<PersonPage> createState() => _PersonPageState();
}

class _PersonPageState extends ConsumerState<PersonPage> {
  bool _following = false;

  @override
  Widget build(BuildContext context) {
    final moved = ref.watch(personMovesProvider.select((m) => m[widget.id]));
    if (moved != null && !_following && (ModalRoute.isCurrentOf(context) ?? true)) {
      _following = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) context.replace(Routes.person(moved));
      });
    }
    return switch (ref.watch(personProvider(widget.id))) {
      final person? => ItemGridPage(
        scope: personScope(person.id),
        title: '',
        emptyTitle: 'No photos',
        header: _Header(person: person),
        actions: [
          PopupMenuButton<void>(
            onSelected: (_) => context.push(Routes.personCover(person.id)),
            itemBuilder: (_) => const [PopupMenuItem(value: null, child: Text('Choose cover'))],
          ),
        ],
      ),
      null => Scaffold(
        appBar: AppBar(),
        body: PeopleGate(
          builder: (_, _) => const StateView.empty(icon: Icons.person_off_outlined, title: personNotFound),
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
    final named = ref.watch(namedPeopleProvider);
    Widget? sameName(String typed) {
      final words = typed.toLowerCase();
      final same = typed.isEmpty
          ? null
          : named.where((p) => p.id != person.id && p.name!.toLowerCase() == words).firstOrNull;
      return same == null ? null : _SameLine(same: same, onMerge: () => _merge(context, same));
    }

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
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    EditableTitle(
                      value: person.name,
                      placeholder: 'Add a name',
                      style: text.headlineSmall,
                      onSave: (name) => changePerson(
                        context,
                        ref.read(peopleClientProvider).rename(person.id, name),
                        person: person.id,
                      ),
                      below: sameName,
                    ),
                    Text(photosText(person.photos), style: text.bodyMedium?.merge(context.textStyles.muted)),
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
                label: const Text('Merge'),
                onPressed: () => context.push(Routes.mergeWith(person.id)),
              ),
              ActionChip(
                avatar: Icon(Icons.visibility_off_outlined, size: IconSizes.small, color: context.palette.muted),
                label: const Text('Hide'),
                onPressed: () => hidePerson(context, person),
              ),
              ActionChip(
                avatar: Icon(Icons.fact_check_outlined, size: IconSizes.small, color: context.palette.muted),
                label: const Text('Review'),
                onPressed: () => context.push(Routes.reviewPerson(person.id)),
              ),
            ],
          ),
        ],
      ),
    );
  }

  /// Merges this person into [same], who keeps the name; the page follows the move.
  void _merge(BuildContext context, Person same) =>
      mergePeople(context, into: same.id, others: [person.id], person: person.id);
}

/// "Kabir has this name. Same person? Merge", under a name being typed.
class _SameLine extends StatelessWidget {
  const _SameLine({required this.same, required this.onMerge});

  final Person same;
  final VoidCallback onMerge;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(top: Space.s),
    child: Row(
      spacing: Space.s,
      children: [
        PersonFace(face: same.cover, size: IconSizes.small),
        Expanded(
          child: Text.rich(
            TextSpan(
              children: [
                TextSpan(text: '${same.name} has this name. Same person? '),
                WidgetSpan(
                  alignment: PlaceholderAlignment.baseline,
                  baseline: TextBaseline.alphabetic,
                  child: GestureDetector(
                    onTap: onMerge,
                    child: Text('Merge', style: TextStyle(color: context.palette.accent)),
                  ),
                ),
              ],
            ),
            style: Theme.of(context).textTheme.bodySmall?.merge(context.textStyles.muted),
          ),
        ),
      ],
    ),
  );
}
