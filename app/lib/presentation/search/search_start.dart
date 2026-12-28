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
import '../../ui/components/prompt_card.dart';
import '../../ui/components/section_header.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../smart_features/smart_features_text.dart';
import 'filter_bar.dart';

void openPhotoSearch(BuildContext context) => unawaited(context.push(Routes.smartFeature(Feature.photoSearch)));

/// Before a search, while the field is empty: Photo search's card until it is ready, the people to pick, and examples
/// to try once it is.
class SearchStartView extends ConsumerWidget {
  const SearchStartView({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    if (!ref.watch(searchProvider.select((s) => s.draft.text.trim().isEmpty))) return const SizedBox.shrink();
    final l10n = context.l10n;
    final photoSearch = ref.watch(photoSearchFeatureProvider);
    final setup = photoSearch == null ? null : _setup(l10n, photoSearch);
    final search = ref.read(searchProvider.notifier);
    return ListView(
      children: [
        if (setup != null)
          PromptCard(
            leading: ProgressRing(value: setup.progress, icon: Icons.auto_awesome),
            title: setup.tone == PromptTone.failed ? l10n.searchPhotoSearchCantLoad : l10n.searchPhotoSearchTitle,
            subtitle: setup.line,
            tone: setup.tone,
            onTap: () => openPhotoSearch(context),
          ),
        if (ref.watch(peopleOnProvider) == true) const _People(),
        if (photoSearch != null && setup == null) ...[
          SectionHeader.close(l10n.searchTryHeader),
          for (final e in ref.watch(searchProvider.select((s) => s.examples)))
            ListRow(
              title: l10n.searchExample(e.name),
              icon: Icons.search,
              onTap: () {
                FocusScope.of(context).unfocus();
                search.type(l10n.searchExample(e.name));
                unawaited(search.submit());
              },
            ),
        ],
      ],
    );
  }
}

/// Null once Photo search has its files and has looked at every photo once.
({String line, double progress, PromptTone tone})? _setup(AppLocalizations l10n, SmartFeature f) => switch (f.state) {
  FeatureOff() => (
    line: l10n.searchPhotoSearchOff(formatBytes(l10n, f.downloadBytes)),
    progress: 0,
    tone: PromptTone.action,
  ),
  FeatureCantLoad() => (line: l10n.searchPhotoSearchAgain, progress: 0, tone: PromptTone.failed),
  FeatureDownloading(:final fraction) => (
    line: l10n.searchPhotoSearchDownloading(percentText(l10n, fraction)),
    progress: fraction,
    tone: PromptTone.plain,
  ),
  FeatureOn() when f.missingBytes > 0 => (
    line: l10n.searchPhotoSearchFinishDownload(formatBytes(l10n, f.missingBytes)),
    progress: 0,
    tone: PromptTone.action,
  ),
  FeatureOn() when !f.firstPassDone => (
    line: l10n.searchPhotoSearchIndexing(percentText(l10n, f.firstPassFraction ?? 0)),
    progress: f.firstPassFraction ?? 0,
    tone: PromptTone.plain,
  ),
  FeatureOn() => null,
};

/// The named people in one row, most photos first. A tap holds the photos to a person.
class _People extends ConsumerWidget {
  const _People();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final named = ref.watch(namedPeopleProvider);
    if (named.isEmpty) return const SizedBox.shrink();
    final l10n = context.l10n;
    final search = ref.read(searchProvider.notifier);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SectionHeader.close(l10n.searchPeopleHeader),
        FaceStrip(
          items: named,
          face: (p) => p.cover,
          size: FaceSizes.tile,
          caption: (p) => p.name,
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          onTap: (p) => unawaited(search.add((value: PersonFilter(p.id), label: p.name))),
          more: MoreFaces(
            size: FaceSizes.tile,
            label: l10n.searchPeopleAllMore(named.length - FaceStrip.most),
            onTap: () => unawaited(openFilter(context, ref, SearchKind.person)),
          ),
        ),
      ],
    );
  }
}
