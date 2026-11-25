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
import 'faces.dart';
import 'naming.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_picker.dart';

/// Edit faces: a box on each face of item [itemId]'s
/// photo but hidden people's, each offering Name…, Someone else… and Not a face.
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
              FaceBoxes(
                items: faces,
                face: (f) => f.face,
                label: (f) => f.name ?? addAName,
                onTap: (f) => _fix(context, ref, f),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _fix(BuildContext context, WidgetRef ref, FaceInItem f) async {
    final fix = await chooseOne(
      context,
      title: f.name ?? addAName,
      plain: true,
      options: _Fix.values,
      label: (fix) => switch (fix) {
        _Fix.name => 'Name…',
        _Fix.someoneElse => 'Someone else…',
        _Fix.notAFace => 'Not a face',
      },
    );
    if (fix == null || !context.mounted) return;
    if (fix == _Fix.notAFace) {
      final people = ref.read(peopleClientProvider);
      await people.ignoreFace(f.face, ignored: true);
      if (context.mounted) {
        showToast(context, 'Not a face', action: ('Undo', () => people.ignoreFace(f.face, ignored: false)));
      }
      return;
    }
    final pick = fix == _Fix.name
        ? await askNewPerson(context, ref.read(namedPeopleProvider))
        : await pickPerson(context, face: f.face, exclude: {?f.personId});
    if (pick != null && context.mounted) await moveFaces(context, [f.face], pick);
  }
}

enum _Fix { name, someoneElse, notAFace }
