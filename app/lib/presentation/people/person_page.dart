// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../library/item_grid_page.dart';
import 'faces.dart';
import 'naming.dart';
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
          PopupMenuButton<_Action>(
            onSelected: (action) => action.run(context, person),
            itemBuilder: (_) => [
              for (final action in _Action.menu) PopupMenuItem(value: action, child: Text(action.menuLabel!)),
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

/// What can be done to a person, from the header's chips and the ⋮ menu.
enum _Action {
  name(Icons.edit_outlined, null),
  merge(Icons.call_merge, 'Merge with…'),
  hide(Icons.visibility_off_outlined, 'Hide'),
  review(Icons.fact_check_outlined, null),
  split(Icons.call_split, 'Split…'),
  cover(null, 'Choose cover'),
  remove(null, 'Remove photos');

  const _Action(this.icon, this.menuLabel);

  /// The chip's icon; null for an action only the menu offers.
  final IconData? icon;

  /// The menu's wording; null for an action only a chip offers.
  final String? menuLabel;

  static const chips = [name, merge, hide, review, split];
  static const menu = [cover, merge, hide, split, remove];

  String chipLabel(Person person) => switch (this) {
    name => person.name == null ? addAName : 'Rename',
    merge => 'Merge',
    hide => 'Hide',
    review => 'Review',
    split => 'Split',
    cover || remove => menuLabel!,
  };

  Future<void> run(BuildContext context, Person person) async {
    switch (this) {
      case name:
        await namePerson(context, person);
      case merge:
        await context.push(Routes.mergeWith(person.id));
      case hide:
        await hidePerson(context, person);
      case review:
        await context.push(Routes.reviewPerson(person.id));
      case split:
        await context.push(Routes.splitPerson(person.id));
      case cover:
        await context.push(Routes.personCover(person.id));
      case remove:
        // The grid's own selection does it: a long press starts it, and it offers "Not …".
        showToast(context, 'Select the photos that aren\'t ${called(person)}');
    }
  }
}

class _Header extends StatelessWidget {
  const _Header({required this.person});

  final Person person;

  @override
  Widget build(BuildContext context) {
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
                  onTap: () => namePerson(context, person),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name ?? addAName,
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
              for (final action in _Action.chips)
                ActionChip(
                  avatar: Icon(action.icon, size: IconSizes.small),
                  label: Text(action.chipLabel(person)),
                  onPressed: () => action.run(context, person),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
