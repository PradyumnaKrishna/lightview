// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/people.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'person_face.dart';

/// Review's Some of them: a group's [faces] four across under "Tap the ones that aren't
/// Asha" ([name]); the [excluded] ones, by key, fade under a cross. [onTap] marks or unmarks one.
class NotThemGrid extends StatelessWidget {
  const NotThemGrid({super.key, required this.name, required this.faces, required this.excluded, required this.onTap});

  final String name;
  final List<Face> faces;
  final Set<String> excluded;
  final ValueChanged<Face> onTap;

  @override
  Widget build(BuildContext context) => CustomScrollView(
    slivers: [
      SliverPadding(
        padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
        sliver: SliverToBoxAdapter(
          child: Text(
            excluded.isEmpty
                ? 'Tap the ones that aren\'t $name'
                : 'Tap the ones that aren\'t $name · ${excluded.length} tapped',
            style: context.textStyles.muted,
          ),
        ),
      ),
      SliverPadding(
        padding: const EdgeInsets.all(Space.l),
        sliver: SliverGrid.count(
          crossAxisCount: 4,
          mainAxisSpacing: Space.m,
          crossAxisSpacing: Space.m,
          children: [
            for (final f in faces) _TapFace(face: f, excluded: excluded.contains(f.key), onTap: () => onTap(f)),
          ],
        ),
      ),
    ],
  );
}

/// A face in Some of them: tapped as not the person, it fades under a cross.
class _TapFace extends StatelessWidget {
  const _TapFace({required this.face, required this.excluded, required this.onTap});

  final Face face;
  final bool excluded;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Semantics(
      button: true,
      selected: excluded,
      child: GestureDetector(
        onTap: onTap,
        child: LayoutBuilder(
          builder: (context, box) => Stack(
            clipBehavior: Clip.none,
            children: [
              Opacity(
                opacity: excluded ? Opacities.disabled : 1,
                child: PersonFace(face: face, size: box.maxWidth),
              ),
              if (excluded)
                Positioned(
                  right: 0,
                  top: 0,
                  child: Container(
                    decoration: BoxDecoration(
                      color: palette.danger,
                      shape: BoxShape.circle,
                      border: Border.all(color: palette.background, width: 2),
                    ),
                    child: Icon(Icons.close, size: IconSizes.badge, color: palette.onAccent),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
