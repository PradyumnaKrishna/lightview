// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../providers/people_providers.dart';
import '../../../ui/face_avatar.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../people/faces.dart';
import '../../people/people_text.dart';
import 'details_people.dart';

/// The Faces sheet's body: every face in item [itemId],
/// the named under "In this photo", the rest under "Not named yet" marked "?", and small faces
/// at the back, when there are 3 or more, folded into one row until it is tapped. The selected
/// face is ringed; a tap on a face goes to [onFace], and Done to [onDone]. Built afresh for each
/// item, so paging folds them again.
class FacesSheet extends ConsumerStatefulWidget {
  FacesSheet({required this.itemId, required this.onFace, required this.onDone}) : super(key: ValueKey(itemId));

  final String itemId;
  final ValueChanged<FaceInItem> onFace;
  final VoidCallback onDone;

  @override
  ConsumerState<FacesSheet> createState() => _FacesSheetState();
}

class _FacesSheetState extends ConsumerState<FacesSheet> {
  bool _expanded = false;

  @override
  Widget build(BuildContext context) {
    final found = ref.watch(facesInProvider(widget.itemId)).value ?? const <FaceInItem>[];
    final selected = ref.watch(selectedFaceInItemProvider(widget.itemId))?.face.key;
    final named = [
      for (final f in found)
        if (f.name != null) f,
    ];
    // A face less than half as wide as the photo's widest is at the back, unless it is named.
    final widest = found.fold(0, (w, f) => math.max(w, f.face.x1 - f.face.x0));
    final back = [
      for (final f in found)
        if (f.name == null && (f.face.x1 - f.face.x0) * 2 < widest) f,
    ];
    if (back.any((f) => f.face.key == selected)) _expanded = true;
    final folded = !_expanded && back.length >= 3;
    final unnamed = [
      for (final f in found)
        if (f.name == null && !(folded && back.contains(f))) f,
    ];
    final text = Theme.of(context).textTheme;
    Widget section(String title, List<FaceInItem> faces) => Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, 0),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          Text(title, style: text.labelMedium?.merge(context.textStyles.muted)),
          Wrap(
            spacing: Space.m,
            runSpacing: Space.m,
            children: [
              for (final f in faces)
                FaceTile(
                  face: f.face,
                  size: faceTileSize,
                  caption: f.name,
                  label: notNamedYet,
                  mark: f.name == null ? FaceMark.unknown : FaceMark.none,
                  selected: f.face.key == selected,
                  onTap: () => widget.onFace(f),
                ),
            ],
          ),
        ],
      ),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.only(left: Space.l, right: Space.s),
          child: Row(
            children: [
              Expanded(child: Text('Faces', style: text.titleLarge)),
              TextButton(onPressed: widget.onDone, child: const Text('Done')),
            ],
          ),
        ),
        if (named.isNotEmpty) section('IN THIS PHOTO · ${named.length}', named),
        if (unnamed.isNotEmpty) section('NOT NAMED YET · ${unnamed.length}', unnamed),
        if (folded) _AtTheBack(faces: back, onTap: () => setState(() => _expanded = true)),
        const SizedBox(height: Space.l),
      ],
    );
  }
}

class _AtTheBack extends StatelessWidget {
  const _AtTheBack({required this.faces, required this.onTap});

  final List<FaceInItem> faces;
  final VoidCallback onTap;

  static const _size = 32.0;

  @override
  Widget build(BuildContext context) {
    final shown = faces.take(3).toList();
    final n = faces.length;
    return Padding(
      padding: const EdgeInsets.only(top: Space.m),
      child: Semantics(
        button: true,
        container: true,
        child: InkWell(
          onTap: onTap,
          child: ConstrainedBox(
            constraints: const BoxConstraints(minHeight: minTouchTarget),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
              child: Row(
                spacing: Space.m,
                children: [
                  SizedBox(
                    width: _size + (shown.length - 1) * _size * 0.6,
                    height: _size,
                    child: Stack(
                      children: [
                        for (final (i, f) in shown.indexed)
                          Positioned(
                            left: i * _size * 0.6,
                            child: Container(
                              padding: const EdgeInsets.all(1.5),
                              decoration: BoxDecoration(
                                color: context.palette.surface,
                                borderRadius: BorderRadius.circular(faceRadius(_size)),
                              ),
                              child: PersonFace(face: f.face, size: _size - 3),
                            ),
                          ),
                      ],
                    ),
                  ),
                  Expanded(
                    child: Text(
                      n == 1 ? '1 small face at the back' : '$n small faces at the back',
                      style: Theme.of(context).textTheme.bodyLarge,
                    ),
                  ),
                  Icon(Icons.chevron_right, color: context.palette.muted),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
