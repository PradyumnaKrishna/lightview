// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/people.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/app_button.dart';
import '../../../ui/components/faces.dart';
import '../../../ui/components/list_row.dart';
import '../../../ui/components/section_header.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';

/// Keyed by item, so paging folds the faces at the back again.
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
    final found = ref.watch(itemFacesProvider(widget.itemId)) ?? const <FaceInItem>[];
    final selected = ref.watch(selectedFaceInItemProvider(widget.itemId))?.face.key;
    final named = [
      for (final f in found)
        if (f.name != null) f,
    ];
    final back = [
      for (final f in found)
        if (f.atBack) f,
    ];
    if (back.any((f) => f.face.key == selected)) _expanded = true;
    final folded = !_expanded && back.isNotEmpty;
    final unnamed = [
      for (final f in found)
        if (f.name == null && !(folded && f.atBack)) f,
    ];
    final text = Theme.of(context).textTheme;
    Widget section(String title, List<FaceInItem> faces) => Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, 0),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.m,
        children: [
          SectionHeader(title, padding: EdgeInsets.zero),
          Wrap(
            spacing: Space.m,
            runSpacing: Space.m,
            children: [
              for (final f in faces)
                FaceTile(
                  face: f.face,
                  size: FaceSizes.detail,
                  caption: f.name,
                  label: context.l10n.peopleNotNamedYet,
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
              Expanded(child: Text(context.l10n.viewerFaces, style: text.titleLarge)),
              AppButton(emphasis: ButtonEmphasis.plain, onPressed: widget.onDone, label: context.l10n.peopleDone),
            ],
          ),
        ),
        if (named.isNotEmpty) section(context.l10n.viewerInThisPhoto(named.length), named),
        if (unnamed.isNotEmpty) section(context.l10n.viewerNotNamedYet(unnamed.length), unnamed),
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

  @override
  Widget build(BuildContext context) {
    final n = faces.length;
    return Padding(
      padding: const EdgeInsets.only(top: Space.m),
      child: ListRow(
        leading: FaceStack(
          faces: [for (final f in faces) f.face],
          size: FaceSizes.stack,
          edge: context.palette.surface,
        ),
        title: context.l10n.viewerFacesAtBack(n),
        chevron: true,
        onTap: onTap,
      ),
    );
  }
}
