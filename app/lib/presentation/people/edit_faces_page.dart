// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/opened.dart';
import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Edit faces: item [itemId]'s photo with a box on
/// each face, labelled with the name or "Add a name"; tapping a box offers Name… (an
/// existing person or a new name), Someone else… and Not a face. Hidden people's faces
/// have no box.
class EditFacesPage extends ConsumerWidget {
  const EditFacesPage({super.key, required this.itemId});

  final String itemId;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final faces = [
      for (final f in ref.watch(facesInProvider(itemId)).value ?? const <FaceInItem>[])
        if (!f.personHidden) f,
    ];
    // The viewer behind this page has the preview open already.
    final photo = switch (ref.watch(openedProvider(itemId)).value) {
      final OpenedPhoto p => p,
      _ => null,
    };
    return Scaffold(
      backgroundColor: palette.mediaBackground,
      appBar: AppBar(
        backgroundColor: palette.mediaBackground,
        foregroundColor: palette.onMedia,
        title: const Text('Edit faces'),
      ),
      body: Center(
        child: AspectRatio(
          // Without the photo, the boxes still show where the faces are.
          aspectRatio: photo == null ? 3 / 4 : photo.width / photo.height,
          child: LayoutBuilder(
            builder: (context, box) => Stack(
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
                for (final f in faces)
                  Positioned(
                    // Thousandths of the upright photo.
                    left: f.face.x0 / 1000 * box.maxWidth,
                    top: f.face.y0 / 1000 * box.maxHeight,
                    width: (f.face.x1 - f.face.x0) / 1000 * box.maxWidth,
                    height: (f.face.y1 - f.face.y0) / 1000 * box.maxHeight,
                    child: _FaceBox(face: f, onTap: () => _fix(context, ref, f)),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Future<void> _fix(BuildContext context, WidgetRef ref, FaceInItem f) async {
    final fix = await chooseOne(
      context,
      title: f.name ?? 'Add a name',
      plain: true,
      options: _Fix.values,
      label: (fix) => switch (fix) {
        _Fix.name => 'Name…',
        _Fix.someoneElse => 'Someone else…',
        _Fix.notAFace => 'Not a face',
      },
    );
    if (fix == null || !context.mounted) return;
    final people = ref.read(peopleClientProvider);
    final PersonOutcome outcome;
    switch (fix) {
      case _Fix.name:
        final named = namedPeople(ref);
        final name = await askPersonName(context, named, required: true);
        if (name == null) return;
        // A name someone has is that person; any other is someone new.
        outcome = switch (named.where((p) => p.name!.toLowerCase() == name.toLowerCase()).firstOrNull) {
          final same? => await people.decide(same.id, [f.face], confirmed: true),
          null => await people.newPerson([f.face], name),
        };
      case _Fix.someoneElse:
        final pick = await pickPerson(context, face: f.face, exclude: {?f.personId});
        if (pick == null || !context.mounted) return;
        // It says where the face went, or that it couldn't.
        await moveFaces(context, ref, [f.face], pick);
        return;
      case _Fix.notAFace:
        await people.ignoreFace(f.face, ignored: true);
        if (context.mounted) {
          showToast(context, 'Not a face', action: ('Undo', () => people.ignoreFace(f.face, ignored: false)));
        }
        return;
    }
    if (outcome is! PersonDone && context.mounted) showToast(context, personNotFound, kind: ToastKind.error);
  }
}

enum _Fix { name, someoneElse, notAFace }

/// A box on a face over the photo, its name or "Add a name" under it.
class _FaceBox extends StatelessWidget {
  const _FaceBox({required this.face, required this.onTap});

  final FaceInItem face;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return GestureDetector(
      onTap: onTap,
      behavior: HitTestBehavior.opaque,
      child: Stack(
        clipBehavior: Clip.none,
        children: [
          Positioned.fill(
            child: DecoratedBox(
              decoration: BoxDecoration(
                border: Border.all(color: palette.onMedia, width: 1.5),
                borderRadius: BorderRadius.circular(Radii.s / 2),
                boxShadow: Shadows.tight,
              ),
            ),
          ),
          // Just under the box; taps reach the box itself.
          Positioned(
            left: 0,
            bottom: 0,
            child: FractionalTranslation(
              translation: const Offset(0, 1),
              child: Padding(
                padding: const EdgeInsets.only(top: Space.xs),
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: 1),
                  decoration: BoxDecoration(color: palette.scrim, borderRadius: BorderRadius.circular(Radii.s / 2)),
                  child: Text(
                    face.name ?? 'Add a name',
                    maxLines: 1,
                    softWrap: false,
                    style: Theme.of(context).textTheme.labelMedium?.copyWith(color: palette.onMedia),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
