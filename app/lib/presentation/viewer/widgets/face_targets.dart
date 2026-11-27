// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../providers/people_providers.dart';
import '../../people/faces.dart';
import '../../people/people_text.dart';

/// A smaller face sits above a larger one it overlaps, so both stay tappable.
class FaceTargets extends ConsumerWidget {
  const FaceTargets({super.key, required this.itemId, required this.onTap});

  final String itemId;
  final ValueChanged<FaceInItem> onTap;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final faces = [...?ref.watch(facesInProvider(itemId)).value]
      ..sort((a, b) => _area(b.face.box).compareTo(_area(a.face.box)));
    return LayoutBuilder(
      builder: (context, space) => Stack(
        children: [
          for (final f in faces)
            Positioned.fromRect(
              rect: Rect.fromLTRB(
                f.face.box.left / 1000 * space.maxWidth,
                f.face.box.top / 1000 * space.maxHeight,
                f.face.box.right / 1000 * space.maxWidth,
                f.face.box.bottom / 1000 * space.maxHeight,
              ),
              child: Semantics(
                button: true,
                label: f.name ?? notNamedYet,
                child: GestureDetector(behavior: HitTestBehavior.opaque, onTap: () => onTap(f)),
              ),
            ),
        ],
      ),
    );
  }

  static double _area(Rect box) => box.width * box.height;
}
