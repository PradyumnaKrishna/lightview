// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/search_query.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/search_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/section_header.dart';
import '../../ui/tokens.dart';
import 'filter_bar.dart';

void openPhotoSearch(BuildContext context) => unawaited(context.push(Routes.smartFeature(Feature.photoSearch)));

/// While the field is empty, the people to pick and, while Photo search is ready, examples to try;
/// quick links; while it isn't ready, a link to it.
class SearchStartView extends ConsumerWidget {
  const SearchStartView({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final ready = ref.watch(photoSearchReadyProvider);
    final empty = ref.watch(searchProvider.select((s) => s.draft.text.trim().isEmpty));
    final examples = ref.watch(searchProvider.select((s) => s.examples));
    final search = ref.read(searchProvider.notifier);
    return ListView(
      children: [
        if (empty && ref.watch(peopleOnProvider) == true) const _PeopleRows(),
        if (ready == PhotoSearchReadiness.ready && empty) ...[
          _heading(l10n.searchTryHeader),
          for (final e in examples)
            ListRow(
              title: l10n.searchExample(e.name),
              icon: Icons.search,
              onTap: () {
                FocusScope.of(context).unfocus();
                search.type(l10n.searchExample(e.name));
                unawaited(search.submit());
              },
            ),
          const Divider(height: Space.l),
        ],
        ListRow(title: l10n.searchRecentlyTaken, icon: Icons.schedule, onTap: () => unawaited(search.browseAll())),
        ListRow(
          title: l10n.searchVideos,
          icon: Icons.videocam_outlined,
          onTap: () => unawaited(search.add((value: const TypeFilter(SearchType.videos), label: null))),
        ),
        ListRow(title: l10n.searchFavorites, icon: Icons.favorite_border, onTap: () => context.push(Routes.favorites)),
        if (ready == PhotoSearchReadiness.notReady)
          Padding(
            padding: const EdgeInsets.only(top: Space.l),
            child: Center(
              child: TextButton(onPressed: () => openPhotoSearch(context), child: Text(l10n.searchPhotoSearchLink)),
            ),
          ),
      ],
    );
  }
}

/// The named people, most photos first, in at most two rows as many as fit; the last cell opens
/// everyone when more are left. A tap holds the photos to a person.
class _PeopleRows extends ConsumerWidget {
  const _PeopleRows();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final named = ref.watch(namedPeopleProvider);
    if (named.isEmpty) return const SizedBox.shrink();
    final l10n = context.l10n;
    final search = ref.read(searchProvider.notifier);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        _heading(l10n.searchPeopleHeader),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: FaceRow(
            items: named,
            size: FaceSizes.tile,
            maxRows: 2,
            tile: (p) => FaceTile(
              face: p.cover,
              size: FaceSizes.tile,
              caption: p.name,
              onTap: () => unawaited(search.add((value: PersonFilter(p.id), label: p.name))),
            ),
            more: (more) => MoreFaces(
              size: FaceSizes.tile,
              more: more,
              caption: l10n.searchPeopleAll,
              label: l10n.searchPeopleAllMore(more),
              onTap: () => unawaited(openFilter(context, ref, SearchKind.person)),
            ),
          ),
        ),
      ],
    );
  }
}

SectionHeader _heading(String text) =>
    SectionHeader(text, padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.s));
