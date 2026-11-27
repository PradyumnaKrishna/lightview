// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../providers/people_providers.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../people/faces.dart';

const faceTileSize = 64.0;

/// Who is in item [itemId], once People is on and found any faces, as the details sheet's People
/// row: the named people in one row, then "+N" for everyone
/// else in the photo, named past the row or not named. [onOpen] opens the Faces sheet with the
/// face tapped selected, or with none for "+N".
class DetailsPeople extends ConsumerWidget {
  const DetailsPeople({super.key, required this.itemId, required this.onOpen});

  final String itemId;
  final ValueChanged<FaceInItem?> onOpen;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    if (ref.watch(peopleOnProvider) != true) return const SizedBox.shrink();
    final found = ref.watch(facesInProvider(itemId)).value ?? const <FaceInItem>[];
    if (found.isEmpty) return const SizedBox.shrink();
    final named = [
      for (final f in found)
        if (f.name != null) f,
    ];
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          Text('PEOPLE', style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted)),
          LayoutBuilder(
            builder: (context, space) {
              final fit = math.max(1, ((space.maxWidth + Space.m) / (faceTileSize + Space.m)).floor());
              final others = found.length - named.length;
              final shown = named.length + (others > 0 ? 1 : 0) <= fit ? named.length : fit - 1;
              return Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                spacing: Space.m,
                children: [
                  for (final f in named.take(shown))
                    FaceTile(face: f.face, size: faceTileSize, caption: f.name, onTap: () => onOpen(f)),
                  if (found.length > shown) _MoreFaces(count: found.length - shown, onTap: () => onOpen(null)),
                ],
              );
            },
          ),
        ],
      ),
    );
  }
}

/// The tile that stands for everyone else in the photo: "+12", captioned "More". The same size
/// as the faces beside it, in the page's colour with a graphite edge, so it reads as a control
/// on the sheet's grey.
class _MoreFaces extends StatelessWidget {
  const _MoreFaces({required this.count, required this.onTap});

  final int count;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) => Semantics(
    button: true,
    container: true,
    label: count == 1 ? '1 more face' : '$count more faces',
    onTap: onTap,
    excludeSemantics: true,
    child: GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        spacing: Space.xs,
        children: [
          Material(
            color: context.palette.background,
            shape: CircleBorder(side: BorderSide(color: context.palette.muted)),
            clipBehavior: Clip.antiAlias,
            child: InkWell(
              onTap: onTap,
              customBorder: const CircleBorder(),
              child: SizedBox.square(
                dimension: faceTileSize,
                child: Center(child: Text('+$count', style: Theme.of(context).textTheme.labelLarge)),
              ),
            ),
          ),
          Text('More', style: Theme.of(context).textTheme.bodyMedium?.merge(context.textStyles.muted)),
        ],
      ),
    ),
  );
}
