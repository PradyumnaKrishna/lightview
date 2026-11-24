// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/people.dart';
import '../../ui/tokens.dart';
import 'person_face.dart';

/// [people]'s round faces three across, as a sliver, each with its name under it when
/// [captions] (unnamed people have none); [selected] ones are ticked, [dimmed] ones faded
/// under a crossed-out eye.
class PeopleGrid extends StatelessWidget {
  const PeopleGrid({
    super.key,
    required this.people,
    required this.captions,
    required this.onTap,
    this.selected = const {},
    this.dimmed = const {},
  });

  final List<Person> people;
  final bool captions;
  final ValueChanged<Person> onTap;

  /// IDs of the people ticked.
  final Set<String> selected;

  /// IDs of the people faded.
  final Set<String> dimmed;

  @override
  Widget build(BuildContext context) {
    final captionHeight = MediaQuery.textScalerOf(context).scale(20);
    return SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          const columns = 3;
          final cell = (constraints.crossAxisExtent - (columns - 1) * Space.s) / columns;
          // A little narrower than its cell, as Apple Photos leaves room between faces.
          final face = cell * 0.86;
          return SliverGrid.builder(
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: columns,
              crossAxisSpacing: Space.s,
              mainAxisSpacing: Space.l,
              mainAxisExtent: face + (captions ? Space.xs + captionHeight : 0),
            ),
            itemCount: people.length,
            itemBuilder: (context, i) {
              final p = people[i];
              return Align(
                alignment: Alignment.topCenter,
                child: FaceWithCaption(
                  face: p.cover,
                  size: face,
                  caption: captions ? p.name : null,
                  selected: selected.contains(p.id),
                  dimmed: dimmed.contains(p.id),
                  onTap: () => onTap(p),
                ),
              );
            },
          );
        },
      ),
    );
  }
}
