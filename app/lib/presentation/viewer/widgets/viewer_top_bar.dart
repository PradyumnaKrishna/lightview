// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/choices_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/progress_line.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../viewer_state.dart';
import 'download_bar.dart';

typedef MarkedOf = bool Function(MediaItem item, Mark mark);

typedef SetMark = void Function(MediaItem item, Mark mark, {required bool on});

class ViewerTopBar extends ConsumerWidget {
  const ViewerTopBar({super.key, required this.item, required this.hidden, required this.marked, required this.onMark});

  final MediaItem? item;

  final bool hidden;
  final MarkedOf marked;
  final SetMark onMark;

  static const height = ControlSizes.compact + 3 * Space.s + ProgressLine.thinHeight;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = this.item;
    final palette = context.palette;
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [palette.scrim, palette.scrim.withValues(alpha: 0)],
        ),
      ),
      child: SafeArea(
        bottom: false,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.m, vertical: Space.s),
              child: SizedBox(
                height: ControlSizes.compact + Space.s,
                child: NavigationToolbar(
                  leading: _Pill(
                    child: IconButton(
                      icon: const Icon(Icons.arrow_back_rounded),
                      tooltip: context.l10n.viewerBack,
                      onPressed: () => Navigator.of(context).pop(),
                    ),
                  ),
                  middle: item == null ? null : _Title(item: item),
                  trailing: item?.trashedUntil != null
                      ? _DaysLeft(until: item!.trashedUntil!)
                      : item == null || (hidden && !(item.isMotionPhoto || item.isLivePhoto))
                      ? null
                      : _Pill(
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (item.isMotionPhoto || item.isLivePhoto) _MotionButton(item: item),
                              if (!hidden)
                                IconButton(
                                  icon: Icon(
                                    marked(item, Mark.favorite)
                                        ? Icons.favorite_rounded
                                        : Icons.favorite_border_rounded,
                                  ),
                                  tooltip: context.l10n.commonFavorite,
                                  onPressed: () => onMark(item, Mark.favorite, on: !marked(item, Mark.favorite)),
                                ),
                            ],
                          ),
                        ),
                ),
              ),
            ),
            if (item != null) _Downloading(item: item),
          ],
        ),
      ),
    );
  }
}

/// Built only while the preview downloads, so the engine pushes no activity the rest of the time.
class _Downloading extends ConsumerWidget {
  const _Downloading({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = item.id;
    final exporting = ref.watch(exportingProvider.select((exports) => exports.containsKey(id)));
    return ref.watch(viewerItemProvider(id).select((item) => item.value?.opened is NotKept)) && !exporting
        ? DownloadBar(itemId: id)
        : const SizedBox(height: ProgressLine.thinHeight);
  }
}

class _Title extends ConsumerWidget {
  const _Title({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    final palette = context.palette;
    final city = ref.watch(viewerItemProvider(item.id).select((i) => i.value?.details?.place?.city));
    final l10n = context.l10n;
    final date = formatWeekday(l10n, item.capturedAt, thisYear: DateTime.now().year);
    final time = formatTime(l10n, item.capturedAt);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          city ?? date,
          style: text.titleSmall?.copyWith(color: palette.onMedia),
          overflow: TextOverflow.ellipsis,
        ),
        Text(
          city == null ? time : l10n.viewerDateTime(date, time),
          style: text.labelSmall?.copyWith(color: palette.onMediaMuted),
          overflow: TextOverflow.ellipsis,
        ),
      ],
    );
  }
}

class _DaysLeft extends StatelessWidget {
  const _DaysLeft({required this.until});

  final DateTime until;

  @override
  Widget build(BuildContext context) => _Pill(
    child: ConstrainedBox(
      constraints: const BoxConstraints(minHeight: minTouchTarget),
      child: Center(
        widthFactor: 1,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: Text(
            context.l10n.trashDaysLeft(daysLeft(until)),
            style: Theme.of(context).textTheme.labelLarge?.copyWith(color: context.palette.onMedia),
          ),
        ),
      ),
    ),
  );
}

class _MotionButton extends ConsumerWidget {
  const _MotionButton({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final clip = ref.watch(
      viewerItemProvider(item.id).select(
        (i) => switch (i.value?.opened) {
          OpenedPhoto(:final motionUri) => motionUri,
          _ => null,
        },
      ),
    );
    final playing = ref.watch(motionPlayingProvider) == item.id;
    final motion = ref.read(motionPlayingProvider.notifier);
    return IconButton(
      icon: Icon(playing ? Icons.motion_photos_pause_outlined : Icons.motion_photos_on_outlined),
      tooltip: playing ? context.l10n.viewerStopMotion : context.l10n.viewerPlayMotion,
      onPressed: clip == null ? null : () => playing ? motion.stop() : motion.play(item.id),
    );
  }
}

class _Pill extends StatelessWidget {
  const _Pill({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Material(
      color: palette.matte,
      elevation: Elevations.floating,
      shadowColor: palette.mediaBackground,
      shape: const StadiumBorder(),
      clipBehavior: Clip.antiAlias,
      child: IconButtonTheme(
        data: IconButtonThemeData(
          style: IconButton.styleFrom(
            foregroundColor: palette.onMedia,
            disabledForegroundColor: palette.onMedia.withValues(alpha: Opacities.disabled),
          ),
        ),
        child: IconTheme.merge(
          data: IconThemeData(color: palette.onMedia),
          child: child,
        ),
      ),
    );
  }
}
