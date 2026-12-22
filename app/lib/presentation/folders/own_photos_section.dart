// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/page_note.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../timeline/item_tile.dart';
import '../timeline/timeline_thumbnails.dart';
import '../timeline/timeline_view.dart';

class OwnPhotosSection extends ConsumerStatefulWidget {
  const OwnPhotosSection({
    super.key,
    required this.scope,
    required this.hidden,
    required this.divider,
    this.titled = true,
  });

  final Scope scope;

  /// Where the folder is hidden, said in place of its photos; null while shown.
  final String? hidden;

  final bool divider;

  /// False where the photos are all the page holds, so a heading would only repeat its title.
  final bool titled;

  @override
  ConsumerState<OwnPhotosSection> createState() => _OwnPhotosSectionState();
}

class _OwnPhotosSectionState extends ConsumerState<OwnPhotosSection> {
  final _thumbnails = ThumbnailQueue();

  @override
  Widget build(BuildContext context) {
    final scope = widget.scope;
    // A hidden folder's files are out of the library, so its scope is empty.
    if (widget.hidden case final hidden?) {
      return SliverList.list(
        children: [
          if (widget.titled) GroupTitle(context.l10n.foldersPhotos, divider: widget.divider),
          PageNote(hidden, padding: const EdgeInsets.symmetric(horizontal: Space.l)),
        ],
      );
    }
    final index = ref.watch(libraryIndexProvider(scope)).value;
    if (index == null || index.itemCount == 0) return const SliverToBoxAdapter();
    final thisYear = DateTime.now().year;
    return SliverMainAxisGroup(
      slivers: [
        if (widget.titled) SliverToBoxAdapter(child: GroupTitle(context.l10n.foldersPhotos, divider: widget.divider)),
        SliverLayoutBuilder(
          builder: (context, constraints) {
            final width = constraints.crossAxisExtent;
            final columns = ((width + Space.gap) / (TimelineView.defaultTile + Space.gap)).ceil().clamp(1, 100);
            final extent = (width - Space.gap * (columns - 1)) / columns;
            return SliverGrid.builder(
              gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: columns,
                mainAxisSpacing: Space.gap,
                crossAxisSpacing: Space.gap,
              ),
              itemCount: index.itemCount,
              // Each tile watches its month: the builder runs after this build.
              itemBuilder: (context, number) => Consumer(
                builder: (context, ref, _) {
                  final (day, at) = index.locate(number);
                  final items = ref.watch(chunkProvider((scope, index.chunks[index.chunkOfDay[day]]))).value;
                  final item = items?[index.days[day].day]?.elementAtOrNull(at);
                  if (item == null) return ColoredBox(color: context.palette.placeholder);
                  return ItemTile(
                    key: ValueKey(item.id),
                    scope: scope,
                    item: item,
                    number: number,
                    extent: extent,
                    thumbnails: _thumbnails,
                    thisYear: thisYear,
                    selectable: false,
                  );
                },
              ),
            );
          },
        ),
      ],
    );
  }
}
