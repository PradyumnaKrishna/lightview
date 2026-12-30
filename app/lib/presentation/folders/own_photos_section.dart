// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/page_note.dart';
import '../../ui/components/photo_card.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../timeline/item_tile.dart';
import '../timeline/timeline_thumbnails.dart';

class OwnPhotosSection extends ConsumerStatefulWidget {
  const OwnPhotosSection({super.key, required this.scope, required this.hidden, required this.columns});

  final Scope scope;

  /// Where the folder is hidden, said above its photos, which show nowhere else; null while shown.
  final String? hidden;

  /// Twice the folders' above, so that two photos are as wide as a folder.
  final int columns;

  static const double gap = Space.xs;

  @override
  ConsumerState<OwnPhotosSection> createState() => _OwnPhotosSectionState();
}

class _OwnPhotosSectionState extends ConsumerState<OwnPhotosSection> {
  final _thumbnails = ThumbnailQueue();

  @override
  Widget build(BuildContext context) {
    final scope = widget.scope;
    final index = ref.watch(libraryIndexProvider(scope)).value;
    final note = switch (widget.hidden) {
      null => null,
      final hidden => SliverToBoxAdapter(child: PageNote(hidden, icon: Icons.visibility_off_outlined)),
    };
    if (index == null || index.itemCount == 0) return note ?? const SliverToBoxAdapter();
    final thisYear = DateTime.now().year;
    final photos = SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l),
      sliver: SliverLayoutBuilder(
        builder: (context, constraints) {
          final extent = (constraints.crossAxisExtent - OwnPhotosSection.gap * (widget.columns - 1)) / widget.columns;
          return SliverGrid.builder(
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: widget.columns,
              mainAxisSpacing: OwnPhotosSection.gap,
              crossAxisSpacing: OwnPhotosSection.gap,
            ),
            itemCount: index.itemCount,
            // Each tile watches its month: the builder runs after this build.
            itemBuilder: (context, number) => ClipRRect(
              borderRadius: _corners(number, index.itemCount),
              child: Consumer(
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
            ),
          );
        },
      ),
    );
    return note == null ? photos : SliverMainAxisGroup(slivers: [note, photos]);
  }

  /// A full first row takes the folders' corners at the page's edges; one that stops short lines up with neither.
  BorderRadius _corners(int number, int count) {
    const own = Radius.circular(Radii.xs);
    final full = count >= widget.columns;
    return BorderRadius.only(
      topLeft: full && number == 0 ? PhotoCard.corner : own,
      topRight: full && number == widget.columns - 1 ? PhotoCard.corner : own,
      bottomLeft: own,
      bottomRight: own,
    );
  }
}
