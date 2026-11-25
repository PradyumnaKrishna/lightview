// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';
import 'faces.dart';
import 'people_actions.dart';

/// Choose cover: person [id]'s faces, clearest first; tapping one makes it their face.
class CoverPage extends ConsumerWidget {
  const CoverPage({super.key, required this.id});

  final String id;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final faces = ref.watch(personFacesProvider(id));
    return Scaffold(
      appBar: AppBar(leading: const CloseButton(), title: const Text('Choose cover')),
      body: AsyncBody(
        values: [faces],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(personFacesProvider(id)),
        builder: (context) => switch (faces.requireValue) {
          final faces when faces.isEmpty => const StateView.empty(
            icon: Icons.face_outlined,
            title: 'No faces to choose from',
          ),
          final faces => CustomScrollView(
            slivers: [
              FaceGrid(items: faces, face: (f) => f, onTap: (f) => _choose(context, ref, f)),
              SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
            ],
          ),
        },
      ),
    );
  }

  Future<void> _choose(BuildContext context, WidgetRef ref, Face face) async {
    final outcome = await changePerson(context, ref.read(peopleClientProvider).setCover(id, face), person: id);
    if (outcome is PersonDone && context.mounted) context.pop();
  }
}
