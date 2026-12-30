// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../routing/routes.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/format.dart';
import '../viewer/viewer_page.dart';
import 'timeline_moving.dart';
import 'timeline_text.dart';
import 'timeline_thumbnails.dart';

/// A [selectable] tile watches only whether it is selected, so a drag-select rebuilds just
/// the tiles it changes.
class ItemTile extends ConsumerWidget {
  const ItemTile({
    super.key,
    required this.scope,
    required this.item,
    required this.number,
    required this.extent,
    required this.thumbnails,
    required this.thisYear,
    this.selectable = true,
  });

  final Scope scope;
  final MediaItem item;
  final int number;
  final double extent;
  final ThumbnailQueue thumbnails;
  final int thisYear;
  final bool selectable;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = item.id;
    final (selecting, selected) = selectable
        ? ref.watch(selectionProvider(scope).select((s) => (s.isNotEmpty, s.contains(id))))
        : (false, false);
    void toggle() => ref.read(selectionProvider(scope).notifier).toggle(id);
    final video = item.kind == MediaKind.video;
    final badges = !TimelineMoving.of(context);
    final l10n = context.l10n;
    final label = tileLabel(l10n, video: video, at: item.capturedAt, thisYear: thisYear);
    final days = switch (item.trashedUntil) {
      final until? => daysLeft(until),
      null => null,
    };
    final archived = item.isArchived && scope is! ArchivedScope;
    final tile = QueuedThumbnail(
      queue: thumbnails,
      order: number,
      image: tileThumbnail(
        item,
        extent,
        MediaQuery.devicePixelRatioOf(context),
        ref.read(libraryClientProvider).phoneThumbnail,
      ),
      builder: (context, image, waiting) => MediaTile(
        image: image,
        waiting: waiting,
        badges: badges,
        label: days != null
            ? l10n.trashTileLabel(label, days)
            : archived
            ? l10n.archiveTileLabel(label)
            : label,
        video: video,
        note: scope is TrashScope && days != null ? l10n.trashDaysLeft(days) : null,
        // A length not read yet (0) shows nothing rather than "0:00".
        duration: switch (item.duration) {
          final d? when d > Duration.zero => formatDuration(d),
          _ => null,
        },
        // Where a search found it comes first. A Live Photo's video is its own item, so only the still is badged.
        badge: days != null && scope is! TrashScope
            ? Icons.delete_outline_rounded
            : archived
            ? Icons.archive_outlined
            : item.isMotionPhoto
            ? Icons.motion_photos_on_outlined
            : item.isLivePhoto && !video
            ? Icons.motion_photos_auto_outlined
            : null,
        favorite: item.isFavorite,
        selecting: selecting,
        selected: selected,
        heroTag: ViewerPage.heroTag(id),
        onTap: selecting ? toggle : () => context.push(Routes.viewerOf(id, number, scope)),
      ),
    );
    // A screen reader's long press starts selecting, as a finger's does.
    return selectable ? Semantics(onLongPress: toggle, child: tile) : tile;
  }
}
