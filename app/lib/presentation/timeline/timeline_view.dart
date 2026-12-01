// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/library_index.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../providers/selection_provider.dart';
import '../../ui/components/action_sheet.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/floating_icon_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/first_frame.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';
import 'timeline_drag_select.dart';
import 'timeline_layout.dart';
import 'timeline_list.dart';
import 'timeline_moving.dart';
import 'timeline_pinch_zoom.dart';
import 'timeline_row.dart';
import 'timeline_scrubber.dart';
import 'timeline_selection.dart';
import 'timeline_thumbnails.dart';

/// Every visible item by capture day, newest first.
///
/// Day counts load first and fix the whole layout ([TimelineLayout]), which one sliver
/// renders ([SliverTimeline]); items then load a month at a time as their rows show, so
/// 15,600 items cost only what is on screen.
class TimelineView extends ConsumerStatefulWidget {
  const TimelineView({
    super.key,
    this.scope = timelineScope,
    this.emptyTitle = 'No photos yet',
    this.emptyMessage = 'Add a folder on the Library tab to see your photos here.',
  });

  /// Whose items: the timeline, or a grid's scope.
  final Scope scope;

  /// What an empty scope says.
  final String emptyTitle;
  final String? emptyMessage;

  static const double defaultTile = 110;

  @override
  ConsumerState<TimelineView> createState() => _TimelineViewState();
}

class _TimelineViewState extends ConsumerState<TimelineView> {
  Scope get scope => widget.scope;

  final _scroll = ScrollController();
  final _scrubbing = ValueNotifier(false);
  final _skipping = ValueNotifier(false);
  TimelineLayout? _layout;

  int? _columns;

  ScrollHoldController? _hold;

  /// A drag selection: the item it started on, whether it selects or deselects, and the
  /// selection before it, which each move recomputes the range on top of.
  ({int anchor, bool select, Set<String> base})? _drag;

  /// The item the drag reached last.
  int _dragTo = 0;

  /// Counts drags, so a range finished late never overwrites a newer drag's.
  int _drags = 0;

  late final _thumbnails = ThumbnailQueue(onScreenReady: scope == timelineScope ? showFirstFrame : null);

  final _arrivals = TimelineArrivals();

  final _moving = ValueNotifier(false);
  Timer? _settleTimer;
  double _lastOffset = 0;

  /// Long enough that the pause as a finger lands for the next swipe does not count as
  /// resting, so badges do not flash between swipes.
  static const _settle = Duration(milliseconds: 250);

  @override
  void initState() {
    super.initState();
    _scroll.addListener(_onScroll);
    // Items that leave the scope leave the selection.
    ref.listenManual(daysProvider(scope), (previous, next) {
      if ((previous?.value, next.value) case (final before?, final after?) when !identical(before, after)) {
        unawaited(_pruneSelection(before, after));
      }
    });
  }

  @override
  void dispose() {
    _settleTimer?.cancel();
    _moving.dispose();
    _hold?.cancel();
    _scroll.dispose();
    _scrubbing.dispose();
    _skipping.dispose();
    super.dispose();
  }

  void _onScroll() {
    final position = _scroll.position;
    final delta = position.pixels - _lastOffset;
    _lastOffset = position.pixels;
    if (delta != 0) _thumbnails.forward = delta > 0;
    _trackVisible();
    if (position.recommendDeferredLoading(context)) {
      _moving.value = true;
      _settleTimer?.cancel();
      _settleTimer = Timer(_settle, () => _moving.value = false);
    }
  }

  /// Tells the thumbnail queue which items are on screen.
  void _trackVisible() {
    final layout = _layout;
    if (layout == null || layout.itemCount == 0 || !_scroll.hasClients) return;
    final position = _scroll.position;
    final top = position.pixels - MediaQuery.paddingOf(context).top;
    _thumbnails.visible = (
      first: layout.itemAt(0, top).$1,
      end: layout.itemAt(layout.width - 1, top + position.viewportDimension).$1 + 1,
    );
  }

  (int, int) _columnRange(double width, double pixelRatio) {
    final fewest = max(1, ((width + Space.gap) / (1.25 * 320 / pixelRatio + Space.gap)).ceil());
    return (fewest, max(fewest, ((width + Space.gap) / (48 + Space.gap)).floor()));
  }

  /// The layout for [index] at [width], made again only when something it depends on
  /// changes. Columns are those pinched this session, else those kept in [settings], else
  /// as many as keep tiles at most [TimelineView.defaultTile] (four on a phone, eight on a
  /// tablet).
  TimelineLayout _layoutFor(
    LibraryIndex index,
    double width,
    double textScale,
    (int, int) range,
    AppSettings? settings,
  ) {
    final layout = _layout;
    final columns = (_columns ?? settings?.timelineColumns ?? (width / (TimelineView.defaultTile + Space.gap)).ceil())
        .clamp(range.$1, range.$2);
    // Only the timeline groups as the user chose; other grids always do.
    final groupByDate = scope != timelineScope || (settings?.groupByDate ?? true);
    if (layout != null &&
        identical(layout.index, index) &&
        layout.width == width &&
        layout.columns == columns &&
        layout.groupByDate == groupByDate &&
        layout.textScale == textScale) {
      return layout;
    }
    // Rows build in this frame and ask for decodes in a microtask: know what is on
    // screen before then.
    scheduleMicrotask(_trackVisible);
    return _layout = TimelineLayout(
      index,
      columns: columns,
      width: width,
      groupByDate: groupByDate,
      textScale: textScale,
    );
  }

  /// Switches to [columns], keeping the item under [focalPoint] where it is on screen: the
  /// new layout is made here and the scroll position corrected to it before the frame,
  /// so no frame shows the new columns at the old place.
  void _zoom(int columns, Offset focalPoint) {
    final layout = _layout;
    if (layout == null || !_scroll.hasClients || _scrubbing.value) return;
    final position = _scroll.position;
    final padding = MediaQuery.paddingOf(context);
    final (item, inRow) = layout.itemAt(focalPoint.dx, position.pixels + focalPoint.dy - padding.top);
    final next = _layout = TimelineLayout(
      layout.index,
      columns: columns,
      width: layout.width,
      groupByDate: layout.groupByDate,
      textScale: layout.textScale,
    );
    final (row, extent) = next.rowOfItem(item);
    final end = padding.top + next.extent + padding.bottom - position.viewportDimension;
    position.correctPixels((row + inRow * extent + padding.top - focalPoint.dy).clamp(0.0, max(0.0, end)));
    _lastOffset = position.pixels;
    _trackVisible();
    setState(() => _columns = columns);
    // Kept across launches.
    unawaited(ref.read(settingsClientProvider).updateSettings(SetTimelineColumns(columns)));
  }

  String? _idOf(TimelineLayout layout, int number) {
    final (day, index) = layout.locate(number);
    final items = ref.read(chunkProvider((scope, layout.chunks[layout.chunkOfDay[day]]))).value?[layout.days[day].day];
    return items != null && index < items.length ? items[index].id : null;
  }

  int _itemAt(TimelineLayout layout, Offset point) =>
      layout.itemAt(point.dx, _scroll.offset + point.dy - MediaQuery.paddingOf(context).top).$1;

  bool _dragStart(Offset point) {
    final layout = _layout;
    // Two fingers pinch and the thumb scrubs: neither selects.
    if (layout == null || _hold != null || _scrubbing.value) return false;
    final item = _itemAt(layout, point);
    final id = _idOf(layout, item);
    if (id == null) return false;
    final selection = ref.read(selectionProvider(scope));
    _drag = (anchor: item, select: !selection.contains(id), base: selection);
    _drags++;
    _dragMove(point);
    unawaited(HapticFeedback.selectionClick());
    return true;
  }

  void _dragMove(Offset point) {
    final layout = _layout;
    final drag = _drag;
    if (layout == null || drag == null) return;
    _dragTo = _itemAt(layout, point);
    _applyDrag(layout, drag);
  }

  void _applyDrag(TimelineLayout layout, ({int anchor, bool select, Set<String> base}) drag) {
    final ids = [for (var n = min(drag.anchor, _dragTo); n <= max(drag.anchor, _dragTo); n++) ?_idOf(layout, n)];
    ref.read(selectionProvider(scope).notifier).apply(drag.base, ids, select: drag.select);
  }

  /// While the finger moves, only items whose month has loaded join the range; at the end
  /// the months it covers load, and the whole range applies.
  Future<void> _dragEnd() async {
    final layout = _layout;
    final drag = _drag;
    _drag = null;
    if (layout == null || drag == null) return;
    final drags = _drags;
    final first = layout.chunkOfDay[layout.locate(min(drag.anchor, _dragTo)).$1];
    final last = layout.chunkOfDay[layout.locate(max(drag.anchor, _dragTo)).$1];
    for (var chunk = first; chunk <= last; chunk++) {
      await ref.read(chunkProvider((scope, layout.chunks[chunk])).future);
    }
    if (mounted && drags == _drags && identical(layout, _layout)) _applyDrag(layout, drag);
  }

  void _dragCancel() {
    final drag = _drag;
    _drag = null;
    if (drag == null) return;
    // A range still loading from this drag must not land afterwards.
    _drags++;
    ref.read(selectionProvider(scope).notifier).apply(drag.base, const [], select: drag.select);
  }

  void _pinching(bool pinching) {
    if (pinching) _dragCancel();
    _hold?.cancel();
    _hold = pinching && _scroll.hasClients ? _scroll.position.hold(() => _hold = null) : null;
  }

  /// Drops selected items that left the scope when its days reload: an item archived or
  /// hidden elsewhere must not stay selected.
  ///
  /// Only a day whose signature moved, or which went, can have lost items, so only the
  /// months holding such days are read again, and only when a selected item was in one.
  /// The months' items before the change come from their loaded chunks; an item can only
  /// be selected from a loaded chunk, though one dropped from the cache since is not
  /// checked.
  Future<void> _pruneSelection(List<LibraryDay> before, List<LibraryDay> after) async {
    final selected = ref.read(selectionProvider(scope));
    if (selected.isEmpty) return;
    final now = {for (final d in after) d.day: d.signature};
    final changed = <DayChunk>{
      for (final d in before)
        if (now[d.day] != d.signature)
          (from: DateTime.utc(d.day.year, d.day.month), until: DateTime.utc(d.day.year, d.day.month + 1)),
    };
    final library = ref.read(libraryClientProvider);
    final gone = <String>{};
    for (final month in changed) {
      final chunk = chunkProvider((scope, month));
      if (!ref.exists(chunk)) continue;
      final were = {
        for (final items in ref.read(chunk).value?.values ?? const <List<MediaItem>>[])
          for (final item in items)
            if (selected.contains(item.id)) item.id,
      };
      if (were.isEmpty) continue;
      final still = {for (final item in await library.itemsBetween(scope, month.from, month.until)) item.id};
      gone.addAll(were.difference(still));
    }
    if (gone.isEmpty || !mounted) return;
    ref.read(selectionProvider(scope).notifier).drop(gone);
    // A drag under way recomputes from its base: the gone items must not come back.
    if (_drag case final drag?) _drag = (anchor: drag.anchor, select: drag.select, base: drag.base.difference(gone));
  }

  // Once shown, the grid stays: a refresh (the library changed) or a failed one keeps the
  // index shown until the next arrives, so the loading and error views come only before
  // the first.
  @override
  Widget build(BuildContext context) => switch (ref.watch(libraryIndexProvider(scope))) {
    // The first layout waits for the user's columns, so the grid is never laid out twice.
    AsyncValue(hasValue: true) when !_settingsKnown => _loading(),
    AsyncValue(value: final index?) when index.itemCount == 0 => StateView.empty(
      icon: Icons.photo_outlined,
      title: widget.emptyTitle,
      message: widget.emptyMessage,
    ),
    AsyncValue(value: final index?) => LayoutBuilder(
      builder: (context, constraints) {
        final media = MediaQuery.of(context);
        final range = _columnRange(constraints.maxWidth, media.devicePixelRatio);
        final settings = ref.watch(settingsProvider).value;
        final layout = _layoutFor(index, constraints.maxWidth, media.textScaler.scale(1), range, settings);
        final selecting = ref.watch(selectionProvider(scope)).isNotEmpty;
        final sheet = selecting ? ActionSheet.heightFor(media.textScaler) : 0.0;
        return PopScope(
          // Back clears a selection before it leaves.
          canPop: !selecting,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop) ref.read(selectionProvider(scope).notifier).clear();
          },
          child: Stack(
            children: [
              MediaQuery(
                data: media.copyWith(padding: media.padding.copyWith(bottom: media.padding.bottom + sheet)),
                child: TimelinePinchZoom(
                  columns: layout.columns,
                  minColumns: range.$1,
                  maxColumns: range.$2,
                  onColumns: _zoom,
                  onPinching: _pinching,
                  child: TimelineSkipping(
                    notifier: _skipping,
                    child: TimelineScrubber(
                      layout: layout,
                      controller: _scroll,
                      scrubbing: _scrubbing,
                      skipping: _skipping,
                      trailing: scope == timelineScope ? _TimelineMenu(groupByDate: layout.groupByDate) : null,
                      pinned: selecting,
                      child: TimelineDragSelect(
                        controller: _scroll,
                        insets: EdgeInsets.only(
                          top: media.padding.top + (selecting ? TimelineSelectionBars.countClearance : 0),
                          bottom: media.padding.bottom + sheet,
                        ),
                        onStart: _dragStart,
                        onMove: _dragMove,
                        onEnd: () => unawaited(_dragEnd()),
                        onCancel: _dragCancel,
                        child: TimelineMoving(
                          notifier: _moving,
                          child: TimelineList(
                            scope: scope,
                            layout: layout,
                            controller: _scroll,
                            thumbnails: _thumbnails,
                            arrivals: _arrivals,
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
              Positioned.fill(
                child: TimelineSelectionBars(scope: scope, selecting: selecting),
              ),
            ],
          ),
        );
      },
    ),
    AsyncError(:final error) => StateView.error(
      title: scope == timelineScope ? 'Could not load the timeline' : 'Could not load this page',
      message: formatReason(error),
      action: AppButton(
        emphasis: ButtonEmphasis.plain,
        onPressed: () => ref.invalidate(daysProvider(scope)),
        label: tryAgain,
      ),
    ),
    _ => _loading(),
  };

  bool get _settingsKnown => ref.watch(settingsProvider.select((s) => s.hasValue || s.hasError));

  Widget _loading() => const StateView.loading();
}

/// The timeline's menu, at the end of the date pill's row:
/// grouping by date or not. Not modal: a touch anywhere else closes it and still scrolls,
/// where a popup route's barrier would hold the timeline still.
class _TimelineMenu extends ConsumerWidget {
  const _TimelineMenu({required this.groupByDate});

  final bool groupByDate;

  @override
  Widget build(BuildContext context, WidgetRef ref) => MenuAnchor(
    menuChildren: [
      CheckboxMenuButton(
        value: groupByDate,
        onChanged: (on) => unawaited(ref.read(settingsClientProvider).updateSettings(SetGroupByDate(on ?? false))),
        child: const Text('Group by date'),
      ),
    ],
    builder: (context, controller, _) => FloatingIconButton(
      icon: Icons.more_vert,
      tooltip: 'Timeline options',
      onPressed: () => controller.isOpen ? controller.close() : controller.open(),
    ),
  );
}
