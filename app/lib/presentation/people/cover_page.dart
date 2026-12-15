// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import 'people_actions.dart';

class CoverPage extends ConsumerStatefulWidget {
  const CoverPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<CoverPage> createState() => _CoverPageState();
}

class _CoverPageState extends ConsumerState<CoverPage> {
  // The engine orders its first page for this size (`Covers.kt`'s COVER_PAGE).
  static const _page = 12;
  var _shown = _page;

  @override
  Widget build(BuildContext context) {
    final faces = ref.watch(personFacesProvider(widget.id));
    return PageScaffold(
      close: true,
      title: context.l10n.peopleChooseCover,
      body: AsyncBody(
        values: [faces],
        onRetry: () => ref.invalidate(personFacesProvider(widget.id)),
        builder: (context) => switch (faces.requireValue) {
          final faces when faces.isEmpty => StateView.empty(
            icon: Icons.face_outlined,
            title: context.l10n.peopleNoFacesForCover,
          ),
          final faces => CustomScrollView(
            slivers: [
              FaceGrid(items: faces.take(_shown).toList(), face: (f) => f, onTap: _choose),
              if (faces.length > _shown)
                SliverToBoxAdapter(
                  child: Center(
                    child: AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => setState(() => _shown += _page),
                      label: context.l10n.commonMore,
                    ),
                  ),
                ),
              SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
            ],
          ),
        },
      ),
    );
  }

  Future<void> _choose(Face face) async {
    final people = ref.read(peopleProvider.notifier);
    final outcome = await changePerson(context, people, people.setCover(widget.id, face));
    if (outcome is PersonDone && mounted) context.pop();
  }
}
