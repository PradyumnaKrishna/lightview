// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/search_query.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../providers/search_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../people/faces.dart';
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
          _Label(l10n.searchTryHeader),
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

class _Label extends StatelessWidget {
  const _Label(this.text);

  final String text;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.s),
    child: Text(text, style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted)),
  );
}

/// The named people, most photos first, in at most two rows as many as fit; the last cell opens
/// everyone when more are left. A tap holds the photos to a person.
class _PeopleRows extends ConsumerWidget {
  const _PeopleRows();

  static const _size = 56.0;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final named = ref.watch(namedPeopleProvider);
    if (named.isEmpty) return const SizedBox.shrink();
    final l10n = context.l10n;
    final search = ref.read(searchProvider.notifier);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        _Label(l10n.searchPeopleHeader),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: LayoutBuilder(
            builder: (context, space) {
              final columns = max(1, ((space.maxWidth + Space.m) / (_size + Space.m)).floor());
              final fit = 2 * columns;
              final shown = named.length <= fit ? named : named.take(fit - 1).toList();
              return Wrap(
                spacing: Space.m,
                runSpacing: Space.m,
                children: [
                  for (final p in shown)
                    FaceTile(
                      face: p.cover,
                      size: _size,
                      caption: p.name,
                      onTap: () => unawaited(search.add((value: PersonFilter(p.id), label: p.name))),
                    ),
                  if (named.length > shown.length)
                    _AllPeople(
                      size: _size,
                      more: named.length - shown.length,
                      onTap: () => unawaited(openFilter(context, ref, SearchKind.person)),
                    ),
                ],
              );
            },
          ),
        ),
      ],
    );
  }
}

class _AllPeople extends StatelessWidget {
  const _AllPeople({required this.size, required this.more, required this.onTap});

  final double size;
  final int more;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Semantics(
      button: true,
      container: true,
      label: context.l10n.searchPeopleAllMore(more),
      onTap: onTap,
      excludeSemantics: true,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.xs,
          children: [
            Material(
              color: context.palette.background,
              shape: CircleBorder(side: BorderSide(color: context.palette.muted)),
              clipBehavior: Clip.antiAlias,
              child: InkWell(
                onTap: onTap,
                customBorder: const CircleBorder(),
                child: SizedBox.square(
                  dimension: size,
                  child: Center(child: Text(context.l10n.searchPeopleMoreBadge(more), style: text.labelLarge)),
                ),
              ),
            ),
            SizedBox(
              width: size,
              child: Text(
                context.l10n.searchPeopleAll,
                textAlign: TextAlign.center,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: text.bodyMedium,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
