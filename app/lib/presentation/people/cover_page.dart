// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';
import 'people_text.dart';
import 'person_face.dart';

/// Choose cover: person [id]'s faces, clearest first, three across; tapping one makes it
/// their face and pops their ID (new when a group became a person).
class CoverPage extends ConsumerStatefulWidget {
  const CoverPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<CoverPage> createState() => _CoverPageState();
}

class _CoverPageState extends ConsumerState<CoverPage> {
  late Future<List<Face>> _faces = ref.read(peopleClientProvider).personFaces(widget.id);

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(leading: const CloseButton(), title: const Text('Choose cover')),
    body: FutureBuilder(
      future: _faces,
      builder: (context, snapshot) => switch (snapshot) {
        AsyncSnapshot(:final data?) when data.isEmpty => const StateView.empty(
          icon: Icons.face_outlined,
          title: 'No faces to choose from',
        ),
        AsyncSnapshot(:final data?) => LayoutBuilder(
          builder: (context, constraints) {
            const columns = 3;
            final face = (constraints.maxWidth - 2 * Space.l - (columns - 1) * Space.s) / columns * 0.86;
            return GridView.count(
              crossAxisCount: columns,
              crossAxisSpacing: Space.s,
              mainAxisSpacing: Space.l,
              padding: const EdgeInsets.all(Space.l),
              children: [
                for (final f in data)
                  Center(
                    child: FaceWithCaption(face: f, size: face, caption: null, onTap: () => _choose(f)),
                  ),
              ],
            );
          },
        ),
        AsyncSnapshot(hasError: true) => StateView.error(
          title: loadFailed,
          action: AppButton(
            onPressed: () => setState(() => _faces = ref.read(peopleClientProvider).personFaces(widget.id)),
            label: tryAgain,
          ),
        ),
        _ => const StateView.loading(),
      },
    ),
  );

  Future<void> _choose(Face face) async {
    final outcome = await ref.read(peopleClientProvider).setCover(widget.id, face);
    if (!mounted) return;
    switch (outcome) {
      case PersonDone(:final id):
        context.pop(id);
      case PersonNotFound() || PersonBadName():
        showToast(context, personNotFound, kind: ToastKind.error);
        context.pop();
    }
  }
}
