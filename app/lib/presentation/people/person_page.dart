// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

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
import 'name_suggestions.dart';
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

  /// The person last shown. A name or merge gives a new ID, and People may drop the old one
  /// before the change says where it went, or list the new one a moment after: until then the
  /// page keeps showing them rather than "not found".
  Person? _last;

  /// Ends the wait for a moved person People never lists, a bug, after [_listWait].
  Timer? _waited;
  static const _listWait = Duration(seconds: 3);

  @override
  void dispose() {
    _waited?.cancel();
    super.dispose();
  }

  Person? _shown(Person? now, {required bool changing, required bool moved}) {
    if (now != null) {
      _waited?.cancel();
      _waited = null;
      return _last = now;
    }
    if (changing) return _last;
    if (!moved) return null;
    _waited ??= Timer(_listWait, () {
      if (mounted) setState(() => _last = null);
    });
    return _last;
  }

  @override
  Widget build(BuildContext context) {
    final moved = ref.watch(personMovesProvider.select((m) => m[widget.id]));
    final now = ref.watch(personProvider(widget.id));
    // Onto the new ID once People lists it: replacing sooner shows a page that knows no one yet.
    if (moved != null && now != null && !_following && (ModalRoute.isCurrentOf(context) ?? true)) {
      _following = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) context.replace(Routes.person(moved));
      });
    }
    // A change names the person by the ID they have now, which differs from the page's after a move.
    final changing = ref.watch(personChangingProvider.select((s) => s.contains(widget.id) || s.contains(_last?.id)));
    return switch (_shown(now, changing: changing, moved: moved != null)) {
      final person? => ItemGridPage(
        scope: personScope(person.id),
        title: '',
        emptyTitle: 'No photos',
        header: _Header(person: person),
        actions: [
          // Not a null value: a menu picking null counts as dismissed, and onSelected never ran.
          PopupMenuButton<void>(
            itemBuilder: (_) => [
              PopupMenuItem(
                onTap: () => context.push(Routes.personCover(person.id)),
                child: const Text('Choose cover'),
              ),
            ],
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
                      // A matching person is the same one, merged; a contact's name is saved as typed.
                      below: (typed, use) => NameSuggestions(
                        typed: typed,
                        exclude: {person.id},
                        personSubtitle: 'Same person? Merge',
                        padding: Space.l,
                        onPerson: (same) => _merge(context, same),
                        onContact: use,
                      ),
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
