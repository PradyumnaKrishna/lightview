// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/faces.dart';
import '../../../ui/components/highlight_ring.dart';

/// A smaller face sits above a larger one it overlaps, so both stay tappable.
class FaceTargets extends ConsumerWidget {
  const FaceTargets({super.key, required this.itemId, required this.onTap});

  final String itemId;
  final ValueChanged<FaceInItem> onTap;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final faces = [...?ref.watch(itemFacesProvider(itemId))]
      ..sort((a, b) => _area(b.face.box).compareTo(_area(a.face.box)));
    return LayoutBuilder(
      builder: (context, space) => Stack(
        children: [
          for (final f in faces)
            Positioned.fromRect(
              rect: f.face.box.onPhoto(space.biggest),
              child: Semantics(
                button: true,
                label: f.name ?? context.l10n.peopleNotNamedYet,
                child: GestureDetector(behavior: HitTestBehavior.opaque, onTap: () => onTap(f)),
              ),
            ),
        ],
      ),
    );
  }

  static double _area(Rect box) => box.width * box.height;
}
