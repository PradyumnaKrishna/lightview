// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/opened.dart';
import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/highlight_ring.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Edit faces: the photo of item [itemId] on top, and every
/// face in it below, in sections; a tap on one opens the picker.
class EditFacesPage extends ConsumerStatefulWidget {
  const EditFacesPage({super.key, required this.itemId});

  final String itemId;

  @override
  ConsumerState<EditFacesPage> createState() => _EditFacesPageState();
}

class _EditFacesPageState extends ConsumerState<EditFacesPage> {
  /// The face touched or being picked for, ringed on the photo.
  FaceInItem? _on;
  bool _showSmall = false;

  /// A face narrower than this, in thousandths of the photo, folds away when no one is named.
  static const _small = 50;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final faces = ref.watch(facesInProvider(widget.itemId)).value ?? const <FaceInItem>[];
    final named = [
      for (final f in faces)
        if (f.name != null) f,
    ];
    final unnamed = [
      for (final f in faces)
        if (f.name == null && f.face.x1 - f.face.x0 >= _small) f,
    ];
    final small = [
      for (final f in faces)
        if (f.name == null && f.face.x1 - f.face.x0 < _small) f,
    ];
    // The viewer behind this page has the preview open already.
    final photo = switch (ref.watch(openedProvider(widget.itemId)).value) {
      final OpenedPhoto p => p,
      _ => null,
    };
    final on = _on;
    FaceGrid<FaceInItem> grid(List<FaceInItem> items, {String? Function(FaceInItem)? caption, FaceMark? mark}) =>
        FaceGrid(
          items: items,
          face: (f) => f.face,
          caption: caption,
          label: notNamedYet,
          mark: mark == null ? null : (_) => mark,
          columns: 5,
          onTap: _pick,
          onHold: (f, held) => setState(() => _on = held ? f : null),
        );
    return Scaffold(
      backgroundColor: palette.mediaBackground,
      appBar: AppBar(
        backgroundColor: palette.mediaBackground,
        foregroundColor: palette.onMedia,
        title: const Text('Edit faces'),
      ),
      body: Column(
        children: [
          Expanded(
            flex: 5,
            child: Center(
              child: AspectRatio(
                // Without the photo, the ring still shows where the face is.
                aspectRatio: photo == null ? 3 / 4 : photo.width / photo.height,
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    if (photo == null)
                      ColoredBox(color: palette.placeholder)
                    else
                      Image.file(
                        File(photo.path),
                        fit: BoxFit.fill,
                        errorBuilder: (_, _, _) => ColoredBox(color: palette.placeholder),
                      ),
                    if (on != null) HighlightRing(box: on.face.box, label: on.name ?? notNamedYet),
                  ],
                ),
              ),
            ),
          ),
          Expanded(
            flex: 6,
            child: ClipRRect(
              borderRadius: const BorderRadius.vertical(top: Radius.circular(Radii.l)),
              child: ColoredBox(
                color: palette.surface,
                child: CustomScrollView(
                  slivers: [
                    if (named.isNotEmpty) ...[
                      SliverToBoxAdapter(child: SectionHeader('In this photo · ${named.length}')),
                      grid(named, caption: (f) => f.name),
                    ],
                    if (unnamed.isNotEmpty) ...[
                      SliverToBoxAdapter(child: SectionHeader('Not named yet · ${unnamed.length}')),
                      grid(unnamed, mark: FaceMark.unknown),
                    ],
                    if (small.isNotEmpty) ...[
                      SliverToBoxAdapter(
                        child: ListRow(
                          title: '${small.length} small ${small.length == 1 ? 'face' : 'faces'} at the back',
                          trailing: Icon(_showSmall ? Icons.expand_less : Icons.expand_more),
                          onTap: () => setState(() => _showSmall = !_showSmall),
                        ),
                      ),
                      if (_showSmall) grid(small, mark: FaceMark.unknown),
                    ],
                    SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  /// Asks who [f] is, among those who aren't another face of the photo's already. A named face
  /// may also be said not to be that person; any may be said not to be a face.
  Future<void> _pick(FaceInItem f) async {
    final people = ref.read(peopleClientProvider);
    final faces = ref.read(facesInProvider(widget.itemId)).value ?? const <FaceInItem>[];
    final name = f.name;
    final notThem = name == null ? null : OtherPick('Not $name');
    final notAFace = OtherPick('Not a face', danger: true);
    setState(() => _on = f);
    final pick = await pickPerson(
      context,
      face: f.face,
      exclude: {for (final other in faces) ?other.personId},
      lastLines: [?notThem, notAFace],
    );
    if (!mounted) return;
    setState(() => _on = null);
    switch (pick) {
      case null:
        break;
      case final PersonTarget target:
        await moveFaces(context, [f.face], target);
      case final OtherPick other when identical(other, notAFace):
        await people.ignoreFace(f.face, ignored: true);
        if (mounted) {
          showToast(context, 'Not a face', action: ('Undo', () => people.ignoreFace(f.face, ignored: false)));
        }
      case OtherPick():
        await changePerson(
          context,
          people.answer(f.personId!, yes: const [], no: [f.face]),
          person: f.personId,
          done: 'Not $name',
          undo: (outcome) => switch (outcome.undo) {
            final handle? => () => people.undo(handle),
            null => null,
          },
          close: false,
        );
    }
  }
}
