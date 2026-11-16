// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/library_index.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../routing/routes.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../viewer/viewer_page.dart';
import 'timeline_layout.dart';
import 'timeline_moving.dart';
import 'timeline_scrubber.dart';
import 'timeline_strings.dart';
import 'timeline_thumbnails.dart';

/// One row of the timeline: [count] tiles from item [first] of [layout], each showing its
/// item once that item's month has loaded, with placeholders while the scrubber's thumb
/// is dragged. Items new to a month that loaded again fade in, as [arrivals] notes them.
class TimelineRow extends StatelessWidget {
  const TimelineRow({
    super.key,
    required this.scope,
    required this.layout,
    required this.thumbnails,
    required this.arrivals,
    required this.first,
    required this.count,
    required this.thisYear,
  });

  final Scope scope;
  final TimelineLayout layout;
  final ThumbnailQueue thumbnails;
  final TimelineArrivals arrivals;
  final int first;
  final int count;
  final int thisYear;

  @override
  Widget build(BuildContext context) => _PlaceholdersWhileScrubbing(
    tileExtent: layout.tileExtent,
    count: count,
    child: _TileRow(
      scope: scope,
      layout: layout,
      thumbnails: thumbnails,
      arrivals: arrivals,
      first: first,
      count: count,
      thisYear: thisYear,
    ),
  );
}

/// Shows [child] unless the scrubber's thumb is being dragged: a drag across years loads
/// and decodes only where it stops. Meanwhile the row draws [count] plain placeholder
/// tiles, so the grid never empties and the images fade in over
/// tiles already there. A fling shows real tiles all the way;
/// their thumbnails are small files on the phone, decoded at tile size.
class _PlaceholdersWhileScrubbing extends StatefulWidget {
  const _PlaceholdersWhileScrubbing({required this.tileExtent, required this.count, required this.child});

  final double tileExtent;
  final int count;
  final Widget child;

  @override
  State<_PlaceholdersWhileScrubbing> createState() => _PlaceholdersWhileScrubbingState();
}

class _PlaceholdersWhileScrubbingState extends State<_PlaceholdersWhileScrubbing> {
  bool _ready = false;

  @override
  Widget build(BuildContext context) {
    // Depending on the scrubbing flag rebuilds this row when the thumb stops.
    final scrubbing = TimelineScrubbing.of(context);
    if (_ready || !scrubbing) {
      _ready = true;
      return widget.child;
    }
    final tile = SizedBox.square(
      dimension: widget.tileExtent,
      child: ColoredBox(color: context.palette.placeholder),
    );
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      spacing: Space.gap,
      children: List.filled(widget.count, tile),
    );
  }
}

/// One row of tiles; each shows its item once that item's month has loaded.
///
/// Tiles are keyed by item, so when a month loads again an item that stayed in its place
/// keeps its tile as it was, and one that moved shows its cached thumbnail at once; only
/// items new to the month fade in ([TimelineArrivals]).
class _TileRow extends ConsumerWidget {
  const _TileRow({
    required this.scope,
    required this.layout,
    required this.thumbnails,
    required this.arrivals,
    required this.first,
    required this.count,
    required this.thisYear,
  });

  final Scope scope;
  final TimelineLayout layout;
  final ThumbnailQueue thumbnails;
  final TimelineArrivals arrivals;
  final int first;
  final int count;
  final int thisYear;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    // Not selecting, a row rebuilds only when selecting starts; while it is, on every change.
    final selecting = ref.watch(selectionProvider(scope).select((s) => s.isNotEmpty));
    final selection = selecting ? ref.watch(selectionProvider(scope)) : const <String>{};
    final moving = TimelineMoving.of(context);
    final pixelRatio = MediaQuery.devicePixelRatioOf(context);
    final tiles = <Widget>[];
    // A row is within one segment, so its items walk forward through a few days at most.
    var (day, index) = layout.locate(first);
    DayChunk? chunk;
    Map<DateTime, List<MediaItem>>? loaded;
    for (var i = 0; i < count; i++, index++) {
      final number = first + i;
      while (index >= layout.days[day].count) {
        day++;
        index = 0;
      }
      // Looked up once per month the row reaches, not per tile.
      if (layout.chunks[layout.chunkOfDay[day]] case final at when at != chunk) {
        chunk = at;
        loaded = ref.watch(chunkProvider((scope, at))).value;
        if (loaded != null) arrivals.see(at, loaded);
      }
      final items = loaded?[layout.days[day].day];
      final item = items != null && index < items.length ? items[index] : null;
      if (tiles.isNotEmpty) tiles.add(const SizedBox(width: Space.gap));
      tiles.add(
        SizedBox.square(
          dimension: layout.tileExtent,
          child: item == null
              ? Semantics(
                  label: 'Loading',
                  child: ColoredBox(color: context.palette.placeholder),
                )
              : _FadeIn(
                  key: ValueKey(item.id),
                  fresh: arrivals.take(chunk!, item.id),
                  child: Semantics(
                    // A screen reader's long press starts selecting, as a finger's does.
                    onLongPress: () => ref.read(selectionProvider(scope).notifier).toggle(item.id),
                    child: QueuedThumbnail(
                      queue: thumbnails,
                      order: number,
                      image: tileThumbnail(item, layout.tileExtent, pixelRatio),
                      builder: (context, image, waiting) => MediaTile(
                        image: image,
                        waiting: waiting,
                        badges: !moving,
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
                        // A Live Photo's video is its own item.
                        badge: item.isMotionPhoto
                            ? Icons.motion_photos_on_outlined
                            : item.isLivePhoto && item.kind != MediaKind.video
                            ? Icons.motion_photos_auto_outlined
                            : null,
                        favorite: item.isFavorite,
                        selecting: selecting,
                        selected: selection.contains(item.id),
                        heroTag: ViewerPage.heroTag(item.id),
                        // While selecting, a tap toggles; otherwise it opens the viewer there.
                        onTap: selecting
                            ? () => ref.read(selectionProvider(scope).notifier).toggle(item.id)
                            : () => context.push(Routes.viewerOf(item.id, number, scope)),
                      ),
                    ),
                  ),
                ),
        ),
      );
    }
    return Padding(
      padding: const EdgeInsets.only(bottom: Space.gap),
      child: Row(children: tiles),
    );
  }
}

/// When a month loads again, only its items new since it last showed fade in.
class TimelineArrivals {
  /// Each month's items as the grid last showed them.
  final _shown = <DayChunk, Map<DateTime, List<MediaItem>>>{};

  /// Each month's items new in its latest load that have not faded in yet. Replaced on
  /// the month's next load, so ones never shown (scrolled past) neither pile up nor fade
  /// in long after they came.
  final _fresh = <DayChunk, Set<String>>{};

  void see(DayChunk chunk, Map<DateTime, List<MediaItem>> items) {
    final before = _shown[chunk];
    if (identical(before, items)) return;
    _shown[chunk] = items;
    if (before == null) return;
    final had = {
      for (final day in before.values)
        for (final item in day) item.id,
    };
    _fresh[chunk] = {
      for (final day in items.values)
        for (final item in day)
          if (!had.contains(item.id)) item.id,
    };
  }

  /// Asking takes it, so an item fades in once.
  bool take(DayChunk chunk, String id) => _fresh[chunk]?.remove(id) ?? false;
}

/// Later builds keep what the first chose: the tween's start counts only when it begins.
class _FadeIn extends StatelessWidget {
  const _FadeIn({super.key, required this.fresh, required this.child});

  final bool fresh;
  final Widget child;

  @override
  Widget build(BuildContext context) => TweenAnimationBuilder<double>(
    tween: Tween(begin: fresh ? 0 : 1, end: 1),
    duration: MediaQuery.disableAnimationsOf(context) ? Duration.zero : Motion.normal,
    curve: Motion.standard,
    builder: (context, opacity, child) => Opacity(opacity: opacity, child: child),
    child: child,
  );
}
