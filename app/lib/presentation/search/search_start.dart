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
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../smart_features/smart_features_text.dart';
import 'filter_bar.dart';

void openPhotoSearch(BuildContext context) => unawaited(context.push(Routes.smartFeature(Feature.photoSearch)));

/// Photo search's row until it is ready; while the field is empty, the people to pick; the examples
/// to try while Photo search is ready and the field empty, or else the quick links in their place.
class SearchStartView extends ConsumerWidget {
  const SearchStartView({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final photoSearch = ref.watch(photoSearchFeatureProvider);
    final setup = photoSearch == null ? null : _setup(l10n, photoSearch);
    final empty = ref.watch(searchProvider.select((s) => s.draft.text.trim().isEmpty));
    final examples = ref.watch(searchProvider.select((s) => s.examples));
    final suggest = empty && photoSearch != null && setup == null && examples.isNotEmpty;
    final search = ref.read(searchProvider.notifier);
    return ListView(
      children: [
        if (setup != null) ...[
          ListRow(
            title: l10n.searchPhotoSearchTitle,
            subtitle: setup.line,
            progress: setup.progress,
            icon: Icons.auto_awesome,
            iconColor: context.palette.accent,
            chevron: true,
            onTap: () => openPhotoSearch(context),
          ),
          const Divider(height: Space.l),
        ],
        if (empty && ref.watch(peopleOnProvider) == true) const _PeopleRows(),
        if (suggest) ...[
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
        ] else ...[
          ListRow(title: l10n.searchRecentlyTaken, icon: Icons.schedule, onTap: () => unawaited(search.browseAll())),
          ListRow(
            title: l10n.searchVideos,
            icon: Icons.videocam_outlined,
            onTap: () => unawaited(search.add((value: const TypeFilter(SearchType.videos), label: null))),
          ),
          ListRow(
            title: l10n.searchFavorites,
            icon: Icons.favorite_border,
            onTap: () => context.push(Routes.favorites),
          ),
        ],
      ],
    );
  }
}

/// Null once Photo search has its files and has looked at every photo once.
({String line, double? progress})? _setup(AppLocalizations l10n, SmartFeature f) => switch (f.state) {
  FeatureOff() => (line: l10n.searchPhotoSearchOff(formatBytes(l10n, f.downloadBytes)), progress: null),
  FeatureCantLoad() => (line: l10n.smartFeaturesStatusCantLoad, progress: null),
  FeatureDownloading(:final fraction) => (
    line: l10n.searchPhotoSearchDownloading(percentText(l10n, fraction)),
    progress: fraction,
  ),
  FeatureOn() when f.missingBytes > 0 => (
    line: l10n.searchPhotoSearchFinishDownload(formatBytes(l10n, f.missingBytes)),
    progress: null,
  ),
  FeatureOn() => switch (f.firstPassFraction) {
    null => null,
    final done => (line: l10n.searchPhotoSearchIndexing(percentText(l10n, done)), progress: done),
  },
};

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
