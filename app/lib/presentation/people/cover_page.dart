// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/library_index.dart';
import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/viewer_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../timeline/timeline_text.dart';
import '../timeline/timeline_thumbnails.dart';
import '../timeline/timeline_view.dart';
import 'people_actions.dart';

/// A person's cover, from the faces suggested or from any of their photos, whose face it finds. Nothing changes until
/// Done.
class CoverPage extends ConsumerStatefulWidget {
  const CoverPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<CoverPage> createState() => _CoverPageState();
}

class _CoverPageState extends ConsumerState<CoverPage> {
  final _scroll = ScrollController();
  Face? _picked;

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final person = ref.watch(personProvider(widget.id));
    final suggested = ref.watch(personFacesProvider(widget.id));
    // The page's ID, not the person's: the engine's scope follows a move.
    final scope = PersonScope(widget.id);
    final index = ref.watch(libraryIndexProvider(scope));
    return PageScaffold(
      close: true,
      title: l10n.peopleChooseCover,
      actions: [
        if (person != null)
          AppButton(emphasis: ButtonEmphasis.plain, onPressed: () => unawaited(_done(person)), label: l10n.commonDone),
      ],
      body: AsyncBody(
        values: [suggested, index],
        onRetry: () => ref
          ..invalidate(personFacesProvider(widget.id))
          ..invalidate(libraryIndexProvider(scope)),
        builder: (context) {
          if (person == null) return StateView.empty(icon: Icons.person_off_outlined, title: l10n.peopleNotFound);
          final cover = _picked ?? person.cover;
          return CustomScrollView(
            controller: _scroll,
            slivers: [
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.only(top: Space.s, bottom: Space.m),
                  child: Center(
                    child: AnimatedSwitcher(
                      duration: Motion.normal,
                      child: PersonFace(key: ValueKey(cover.key), face: cover, size: FaceSizes.cover),
                    ),
                  ),
                ),
              ),
              if (suggested.requireValue case final faces when faces.isNotEmpty) ...[
                SliverToBoxAdapter(child: SectionHeader.close(l10n.peopleCoverSuggested)),
                SliverToBoxAdapter(
                  child: FaceStrip(
                    items: faces,
                    face: (f) => f,
                    size: FaceSizes.tile,
                    mark: (f) => f.key == cover.key ? FaceMark.picked : FaceMark.none,
                    padding: const EdgeInsets.symmetric(horizontal: Space.l),
                    onTap: (f) => setState(() => _picked = f),
                  ),
                ),
              ],
              SliverToBoxAdapter(child: SectionHeader.close(l10n.peopleCoverPhotos)),
              _Photos(scope: scope, index: index.requireValue, chosen: cover.itemId, onTap: _fromPhoto),
              SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
            ],
          );
        },
      ),
    );
  }

  Future<void> _fromPhoto(String itemId) async {
    final face = await faceOf(ref, widget.id, itemId);
    if (face == null || !mounted) return;
    setState(() => _picked = face);
    await _scroll.animateTo(0, duration: Motion.slow, curve: Motion.enter);
  }

  Future<void> _done(Person person) async {
    final picked = _picked;
    if (picked == null || picked.key == person.cover.key) return context.pop();
    final people = ref.read(peopleProvider.notifier);
    final outcome = await changePerson(context, people, people.setCover(widget.id, picked));
    if (outcome is PersonDone && mounted) context.pop();
  }
}

/// Every photo of [scope], undated: a grid to pick from, not to browse.
class _Photos extends StatelessWidget {
  const _Photos({required this.scope, required this.index, required this.chosen, required this.onTap});

  final Scope scope;
  final LibraryIndex index;
  final String chosen;
  final ValueChanged<String> onTap;

  @override
  Widget build(BuildContext context) => SliverLayoutBuilder(
    builder: (context, constraints) {
      final columns = (constraints.crossAxisExtent / (TimelineView.defaultTile + Space.gap)).ceil();
      final extent = (constraints.crossAxisExtent - (columns - 1) * Space.gap) / columns;
      return SliverGrid.builder(
        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: columns,
          mainAxisSpacing: Space.gap,
          crossAxisSpacing: Space.gap,
        ),
        itemCount: index.itemCount,
        itemBuilder: (context, number) => Consumer(
          builder: (context, ref, _) {
            final item = ref.watch(listedItemProvider((scope, index, number)));
            if (item == null) return const MediaTile(label: '', waiting: true);
            return MediaTile(
              image: tileThumbnail(
                item,
                extent,
                MediaQuery.devicePixelRatioOf(context),
                ref.read(libraryClientProvider).phoneThumbnail,
              ),
              label: tileLabel(context.l10n, video: false, at: item.capturedAt, thisYear: DateTime.now().year),
              badges: false,
              selecting: item.id == chosen,
              selected: item.id == chosen,
              onTap: () => onTap(item.id),
            );
          },
        ),
      );
    },
  );
}
