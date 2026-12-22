// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'item_tile.dart';
import 'timeline_layout.dart';
import 'timeline_scrubber.dart';
import 'timeline_thumbnails.dart';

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
  Widget build(BuildContext context) => _PlaceholdersWhileSkipping(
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

/// While the scrubber's thumb skips, shows plain placeholders, so a fast drag across years
/// decodes only where it slows or stops. A fling shows real tiles: thumbnails are small.
class _PlaceholdersWhileSkipping extends StatefulWidget {
  const _PlaceholdersWhileSkipping({required this.tileExtent, required this.count, required this.child});

  final double tileExtent;
  final int count;
  final Widget child;

  @override
  State<_PlaceholdersWhileSkipping> createState() => _PlaceholdersWhileSkippingState();
}

class _PlaceholdersWhileSkippingState extends State<_PlaceholdersWhileSkipping> {
  bool _ready = false;

  @override
  Widget build(BuildContext context) {
    // Depending on the skipping flag rebuilds this row when the thumb slows or stops.
    if (_ready || !TimelineSkipping.of(context)) {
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
    final tiles = <Widget>[];
    // A row is within one segment, so its items walk forward through a few days at most.
    var (day, index) = layout.locate(first);
    DayChunk? chunk;
    Map<DateTime, List<MediaItem>>? loaded;
    for (var i = 0; i < count; i++, index++) {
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
      tiles.add(
        SizedBox.square(
          key: item == null ? null : ValueKey(item.id),
          dimension: layout.tileExtent,
          child: item == null
              ? Semantics(
                  label: context.l10n.commonLoading,
                  child: ColoredBox(color: context.palette.placeholder),
                )
              : _FadeIn(
                  fresh: arrivals.take(chunk!, item.id),
                  child: ItemTile(
                    scope: scope,
                    item: item,
                    number: first + i,
                    extent: layout.tileExtent,
                    thumbnails: thumbnails,
                    thisYear: thisYear,
                  ),
                ),
        ),
      );
    }
    return Padding(
      padding: const EdgeInsets.only(bottom: Space.gap),
      child: Row(spacing: Space.gap, children: tiles),
    );
  }
}

/// When a month loads again, only its items new since it last showed fade in.
class TimelineArrivals {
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

/// Fades in newly arrived tiles without allocating a ticker for already-present tiles.
class _FadeIn extends StatefulWidget {
  const _FadeIn({required this.fresh, required this.child});

  final bool fresh;
  final Widget child;

  @override
  State<_FadeIn> createState() => _FadeInState();
}

class _FadeInState extends State<_FadeIn> {
  late bool _fading = widget.fresh;

  @override
  Widget build(BuildContext context) {
    if (!_fading || MediaQuery.disableAnimationsOf(context)) return widget.child;
    return TweenAnimationBuilder<double>(
      tween: Tween(begin: 0, end: 1),
      duration: Motion.normal,
      curve: Motion.standard,
      onEnd: () {
        if (mounted) setState(() => _fading = false);
      },
      builder: (context, opacity, child) => Opacity(opacity: opacity, child: child),
      child: widget.child,
    );
  }
}
