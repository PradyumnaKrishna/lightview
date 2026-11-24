// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/people_providers.dart';
import '../../ui/face_avatar.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

/// [face] as a [FaceAvatar] [size] across, its picture asked of the engine once while shown.
class PersonFace extends ConsumerWidget {
  const PersonFace({super.key, required this.face, required this.size, this.selected = false});

  final Face face;
  final double size;
  final bool selected;

  @override
  Widget build(BuildContext context, WidgetRef ref) =>
      FaceAvatar(path: ref.watch(faceImageProvider(face)).value, size: size, selected: selected);
}

/// A face with its caption under it, for grids and rows of people: [caption] null for no
/// caption (someone not named yet), whose space is kept so rows line up. [dimmed] fades it
/// under a crossed-out eye: someone hidden, in Hide people.
class FaceWithCaption extends StatelessWidget {
  const FaceWithCaption({
    super.key,
    required this.face,
    required this.size,
    required this.caption,
    this.selected = false,
    this.dimmed = false,
    this.onTap,
  });

  final Face face;
  final double size;
  final String? caption;
  final bool selected;
  final bool dimmed;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final caption = this.caption;
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(Radii.m),
      child: Semantics(
        button: onTap != null,
        selected: selected || dimmed,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.xs,
          children: [
            if (dimmed)
              Stack(
                alignment: Alignment.center,
                children: [
                  Opacity(
                    opacity: Opacities.disabled,
                    child: PersonFace(face: face, size: size),
                  ),
                  Icon(Icons.visibility_off_outlined, size: IconSizes.regular, color: context.palette.text),
                ],
              )
            else
              PersonFace(face: face, size: size, selected: selected),
            if (caption != null)
              SizedBox(
                width: size,
                child: Text(
                  caption,
                  textAlign: TextAlign.center,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: Theme.of(context).textTheme.bodyMedium,
                ),
              ),
          ],
        ),
      ),
    );
  }
}
