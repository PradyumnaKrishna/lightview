// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../timeline/timeline_strings.dart';
import '../timeline/timeline_thumbnails.dart';
import '../timeline/timeline_view.dart';
import '../viewer/viewer_page.dart';

/// The photos directly in a folder ([scope]), newest first, as a plain grid: a folder holds
/// few enough that dates, the scrubber and selection would add nothing. A tile opens the
/// viewer within them. Nothing while there are none, unless the folder is [hidden].
class OwnPhotosSection extends ConsumerWidget {
  const OwnPhotosSection({super.key, required this.scope, required this.hidden, required this.divider});

  final Scope scope;

  /// Where the folder is hidden, said in place of its photos; null while shown.
  final String? hidden;

  final bool divider;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final muted = context.textStyles.muted;
    // A hidden folder's files are out of the library, so its scope is empty.
    if (hidden case final hidden?) {
      return SliverList.list(
        children: [
          GroupTitle('Photos', divider: divider),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: Space.l),
            child: Text(hidden, style: muted),
          ),
        ],
      );
    }
    final index = ref.watch(libraryIndexProvider(scope)).value;
    if (index == null || index.itemCount == 0) return const SliverToBoxAdapter();
    final thisYear = DateTime.now().year;
    return SliverMainAxisGroup(
      slivers: [
        SliverToBoxAdapter(child: GroupTitle('Photos', divider: divider)),
        SliverGrid.builder(
          gridDelegate: const SliverGridDelegateWithMaxCrossAxisExtent(
            maxCrossAxisExtent: TimelineView.defaultTile,
            mainAxisSpacing: Space.gap,
            crossAxisSpacing: Space.gap,
          ),
          itemCount: index.itemCount,
          itemBuilder: (context, number) {
            final (day, at) = index.locate(number);
            final items = ref.watch(chunkProvider((scope, index.chunks[index.chunkOfDay[day]]))).value;
            final item = items?[index.days[day].day]?.elementAtOrNull(at);
            if (item == null) return ColoredBox(color: context.palette.placeholder);
            return LayoutBuilder(
              builder: (context, box) => MediaTile(
                image: tileThumbnail(item, box.maxWidth, MediaQuery.devicePixelRatioOf(context)),
                label: TimelineStrings.tile(
                  video: item.kind == MediaKind.video,
                  at: item.capturedAt,
                  thisYear: thisYear,
                ),
                video: item.kind == MediaKind.video,
                // A length not read yet (0) shows nothing rather than "0:00".
                duration: switch (item.duration) {
                  final d? when d > Duration.zero => TimelineStrings.duration(d),
                  _ => null,
                },
                favorite: item.isFavorite,
                heroTag: ViewerPage.heroTag(item.id),
                onTap: () => context.push(Routes.viewerOf(item.id, number, scope)),
              ),
            );
          },
        ),
      ],
    );
  }
}
