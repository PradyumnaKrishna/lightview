// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/export.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../domain/models/people.dart';
import '../../../providers/engine_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/highlight_ring.dart';
import '../../../ui/components/toast.dart';
import '../../../ui/format.dart';
import '../../../ui/image_cache.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../choices/choice_actions.dart';
import '../../people/faces.dart';
import '../../timeline/timeline_text.dart';
import '../viewer_page.dart';
import '../viewer_state.dart';
import 'download_pill.dart';
import 'face_menu.dart';
import 'face_targets.dart';
import 'motion_clip.dart';
import 'video_view.dart';
import 'viewer_notice.dart';
import 'viewer_pill.dart';
import 'zoomable_image.dart';

/// One page of the viewer: [item] fitted to the screen, the timeline's thumbnail at once
/// under the preview the engine opens, or under why it can't be shown.
///
/// The [settled] page and its neighbours ([prepared]) open their item, without downloading,
/// so a swipe lands on a page already drawn; a fling builds every page it passes, and those
/// open nothing. Only the settled page downloads a preview not kept yet, and only it flies
/// back to the grid.
class AssetPage extends ConsumerStatefulWidget {
  const AssetPage({
    super.key,
    required this.item,
    required this.settled,
    required this.prepared,
    required this.barsVisible,
    required this.facesOpen,
    required this.onFace,
    required this.onZoomChanged,
    required this.onInfo,
  });

  final MediaItem item;
  final bool settled;
  final bool prepared;

  final bool barsVisible;

  final bool facesOpen;

  final ValueChanged<FaceInItem>? onFace;
  final ValueChanged<bool> onZoomChanged;

  /// Opens the details panel, offered when the item can't be displayed.
  final VoidCallback onInfo;

  @override
  ConsumerState<AssetPage> createState() => _AssetPageState();
}

class _AssetPageState extends ConsumerState<AssetPage> {
  bool _atLimit = false;

  /// Zoomed in at all: the face's menu steps aside, as it is placed on the fitted photo.
  bool _zoomed = false;

  ProviderSubscription<bool>? _fetching;

  @override
  void initState() {
    super.initState();
    _followSettled();
  }

  @override
  void didUpdateWidget(AssetPage old) {
    super.didUpdateWidget(old);
    if (old.settled != widget.settled || old.item.id != widget.item.id) _followSettled();
  }

  @override
  void dispose() {
    _fetching?.close();
    super.dispose();
  }

  void _followSettled() {
    _fetching?.close();
    _fetching = null;
    if (!widget.settled) return;
    final item = viewerItemProvider(widget.item.id);
    _fetching = ref.listenManual(item.select((i) => i.value?.opened is NotKept), (_, notKept) {
      if (notKept) unawaited(ref.read(item.notifier).fetch());
    }, fireImmediately: true);
  }

  @override
  Widget build(BuildContext context) {
    final item = widget.item;
    final opened = widget.prepared || widget.settled
        ? ref.watch(viewerItemProvider(item.id).select((i) => i.whenData((i) => i.opened)))
        : null;
    final preview = switch (opened?.value) {
      final OpenedPhoto p => p,
      _ => null,
    };
    final asked = widget.settled && ref.watch(originalAskedProvider.select((ids) => ids.contains(item.id)));
    final original = asked ? ref.watch(originalProvider(item.id)) : null;
    return Semantics(
      label: tileLabel(video: item.kind == MediaKind.video, at: item.capturedAt, thisYear: DateTime.now().year),
      image: true,
      child: Stack(
        fit: StackFit.expand,
        children: [
          switch (opened?.value) {
            OpenedVideo(:final uri, :final posterPath) => Stack(
              fit: StackFit.expand,
              children: [
                _framed(item, item.width, item.height, [if (posterPath != null) _layer(ViewerImage(posterPath))]),
                VideoView(key: ValueKey(uri), uri: uri, posterPath: posterPath, controlsVisible: widget.barsVisible),
              ],
            ),
            _ => _photo(item, opened, preview, original?.value),
          },
          // The viewer's one place for a download. It steps aside while a toast shows there,
          // so the two never stack.
          Positioned(
            left: 0,
            right: 0,
            bottom: MediaQuery.paddingOf(context).bottom + 112,
            child: ValueListenableBuilder(
              valueListenable: toastShowing,
              builder: (context, toast, pill) => IgnorePointer(
                ignoring: toast,
                child: AnimatedOpacity(opacity: toast ? 0 : 1, duration: Motion.fast, child: pill),
              ),
              child: Center(
                child: AnimatedSwitcher(duration: Motion.fast, child: _pill(item, preview, asked, original)),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _pill(MediaItem item, OpenedPhoto? preview, bool asked, AsyncValue<Opened>? original) {
    final palette = context.palette;
    final export = widget.settled ? ref.watch(exportingProvider.select((exports) => exports[item.id])) : null;
    return switch (original) {
      _ when export == Export.share => DownloadPill(
        itemId: item.id,
        label: (p) => p == null ? 'Preparing to share · Tap to stop' : 'Sharing · ${_of(p)} · Tap to stop',
        onTap: () => ref.read(viewerClientProvider).cancelExport(),
      ),
      _ when export == Export.save => DownloadPill(
        itemId: item.id,
        label: (p) => p == null ? 'Saving the original · Tap to stop' : 'Saving · ${_of(p)} · Tap to stop',
        onTap: () => ref.read(viewerClientProvider).cancelExport(),
      ),
      AsyncLoading() => DownloadPill(itemId: item.id, label: _originalProgress),
      AsyncData(value: NotOpened(:final reason)) => ViewerPill(
        icon: Icon(Icons.error_outline, size: IconSizes.small, color: palette.danger),
        label: _notOpened(reason),
        onTap: _canRetry(reason) ? () => ref.invalidate(originalProvider(item.id)) : null,
      ),
      _ when !asked && _atLimit && preview != null && _originalIsLarger(item, preview) => ViewerPill(
        icon: Icon(Icons.hd_outlined, size: IconSizes.small, color: palette.accent),
        label: 'View original · ${formatBytes(preview.originalBytes)}',
        onTap: () => ref.read(originalAskedProvider.notifier).ask(item.id),
      ),
      _ => const SizedBox.shrink(),
    };
  }

  Widget _photo(MediaItem item, AsyncValue<Opened>? opened, OpenedPhoto? preview, Opened? original) {
    final palette = context.palette;
    final shown = switch (original) {
      final OpenedPhoto p => p,
      _ => null,
    };
    final motionUri = preview?.motionUri;
    final selected = ref.watch(selectedFaceInItemProvider(item.id));
    final playing = widget.settled && motionUri != null && ref.watch(motionPlayingProvider) == item.id;
    // The decoded image knows its real shape; the catalog's is unknown (0) until details are read.
    final (width, height) = preview == null ? (item.width, item.height) : (preview.width, preview.height);
    return Stack(
      fit: StackFit.expand,
      children: [
        ZoomableImage(
          imageSize: shown != null
              ? Size(shown.width.toDouble(), shown.height.toDouble())
              : Size(math.max(width, 1).toDouble(), math.max(height, 1).toDouble()),
          onZoomChanged: (zoomed) {
            if (zoomed != _zoomed) setState(() => _zoomed = zoomed);
            widget.onZoomChanged(zoomed);
          },
          onAtLimit: (atLimit) {
            if (atLimit != _atLimit) setState(() => _atLimit = atLimit);
          },
          child: _framed(item, width, height, [
            if (preview != null) _layer(ViewerImage(preview.path)),
            if (shown != null) _layer(ViewerImage(shown.path)),
            if ((widget.settled, widget.onFace) case (true, final onFace?)) FaceTargets(itemId: item.id, onTap: onFace),
            if (selected != null) HighlightRing(box: selected.face.box),
            if (playing)
              MotionClip(
                key: ValueKey(motionUri),
                uri: motionUri,
                onEnd: () => ref.read(motionPlayingProvider.notifier).stop(),
              ),
          ]),
        ),
        if (selected != null && widget.facesOpen && !_zoomed)
          LayoutBuilder(
            builder: (context, page) => FaceMenu(
              face: selected,
              faces: ref.watch(itemFacesProvider(item.id)) ?? const [],
              faceRect: _onPage(selected.face.box, page.biggest, width, height),
            ),
          ),
        ...switch (opened) {
          AsyncData(value: NotOpened(:final reason)) => [
            ViewerNotice(
              _notOpened(reason),
              retry: _canRetry(reason) ? () => ref.invalidate(viewerItemProvider(item.id)) : null,
              info: reason == NotOpenedReason.undecodable ? widget.onInfo : null,
            ),
          ],
          AsyncError() => [
            ViewerNotice(
              _notOpened(NotOpenedReason.unavailable),
              retry: () => ref.invalidate(viewerItemProvider(item.id)),
            ),
          ],
          _ => [
            if (item.kind == MediaKind.video)
              Center(
                child: Icon(Icons.play_circle_outline, size: IconSizes.large, color: palette.onMedia),
              ),
          ],
        },
      ],
    );
  }

  /// The original has more to show than the preview: more pixels by a tenth (a small
  /// photo's preview is already all of it), or, before its size is read, any bytes.
  static bool _originalIsLarger(MediaItem item, OpenedPhoto preview) {
    if (preview.originalBytes <= 0) return false;
    final long = math.max(item.width, item.height);
    return long == 0 || long > math.max(preview.width, preview.height) * 1.1;
  }

  static bool _canRetry(NotOpenedReason reason) =>
      reason == NotOpenedReason.unavailable ||
      reason == NotOpenedReason.waitingForWifi ||
      reason == NotOpenedReason.stopped;

  static String _of(({int bytes, int? total}) p) =>
      p.total == null ? formatBytes(p.bytes) : '${formatBytes(p.bytes)} of ${formatBytes(p.total!)}';

  static Rect _onPage(Rect box, Size page, int width, int height) {
    final aspect = width > 0 && height > 0 ? width / height : 1.0;
    final w = math.min(page.width, page.height * aspect);
    final h = w / aspect;
    final origin = Offset((page.width - w) / 2, (page.height - h) / 2);
    return Rect.fromLTRB(
      origin.dx + box.left / 1000 * w,
      origin.dy + box.top / 1000 * h,
      origin.dx + box.right / 1000 * w,
      origin.dy + box.bottom / 1000 * h,
    );
  }

  Widget _framed(MediaItem item, int width, int height, List<Widget> layers) {
    final palette = context.palette;
    final thumbnail = item.thumbnailPath;
    return Center(
      child: AspectRatio(
        aspectRatio: width > 0 && height > 0 ? width / height : 1,
        // HeroMode rather than leaving the hero out, so a page keeps its state (zoom,
        // video) when it stops or starts being the settled one.
        child: HeroMode(
          enabled: widget.settled,
          child: Hero(
            tag: ViewerPage.heroTag(item.id),
            flightShuttleBuilder: (_, _, _, _, _) => switch (thumbnail) {
              final path? => Image(image: FileImage(File(path)), fit: BoxFit.cover, gaplessPlayback: true),
              null => ColoredBox(color: palette.placeholder),
            },
            child: Stack(
              fit: StackFit.expand,
              children: [
                if (thumbnail != null)
                  Image(
                    image: FileImage(File(thumbnail)),
                    fit: BoxFit.contain,
                    gaplessPlayback: true,
                    errorBuilder: (_, _, _) => const SizedBox.shrink(),
                  )
                else
                  ColoredBox(color: palette.placeholder),
                ...layers,
              ],
            ),
          ),
        ),
      ),
    );
  }

  // Drawn once decoded, so the layer below shows meanwhile; a file gone leaves it too. A layer
  // decoded before it shows (a neighbour readied off screen) just appears; a later one fades in.
  static Widget _layer(ImageProvider image) => Image(
    image: image,
    fit: BoxFit.contain,
    gaplessPlayback: true,
    frameBuilder: (_, child, frame, sync) => sync
        ? child
        : AnimatedOpacity(opacity: frame == null ? 0 : 1, duration: Motion.fast, curve: Motion.standard, child: child),
    errorBuilder: (_, _, _) => const SizedBox.shrink(),
  );
}

/// Why an item or its original isn't shown.
String _notOpened(NotOpenedReason reason) => switch (reason) {
  NotOpenedReason.waitingForWifi =>
    'Photos you open are set to Wi-Fi only. Connect to Wi-Fi, or change it in Settings › Data and battery.',
  NotOpenedReason.undecodable => 'This phone can\'t display this file.',
  NotOpenedReason.noAccess => 'Light View can\'t read Drive. Sign in again in Library › Cloud.',
  NotOpenedReason.unavailable => 'Can\'t reach Drive right now.',
  NotOpenedReason.gone => 'This file is no longer in the library.',
  NotOpenedReason.stopped => 'Download stopped.',
};

/// The original pill while it downloads: "Original · 1.2 MB of 6.2 MB".
String _originalProgress(ReadProgress? progress) => switch (progress) {
  null => 'Preparing original…',
  (:final bytes, total: final total?) => 'Original · ${formatBytes(bytes)} of ${formatBytes(total)}',
  (:final bytes, total: null) => 'Original · ${formatBytes(bytes)}',
};
