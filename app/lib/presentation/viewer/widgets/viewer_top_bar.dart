// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../domain/models/repair.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/progress_line.dart';
import '../../../ui/format.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../choices/choice_actions.dart';
import '../../repair/repair_sheet.dart';
import '../../timeline/timeline_text.dart';
import '../viewer_state.dart';
import 'download_bar.dart';

typedef MarkedOf = bool Function(MediaItem item, Mark mark);

/// Sets or clears [mark] on [item] in the viewer.
typedef SetMark = void Function(MediaItem item, Mark mark, {required bool on});

/// A round back button, the place
/// and date centred, and the actions together in a pill, over a gradient;
/// under it, a thin bar while something the user opened downloads.
class ViewerTopBar extends ConsumerWidget {
  const ViewerTopBar({
    super.key,
    required this.item,
    required this.hidden,
    required this.marked,
    required this.onMark,
    required this.onInfo,
  });

  final MediaItem? item;

  final bool hidden;
  final MarkedOf marked;
  final SetMark onMark;
  final VoidCallback onInfo;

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
                      icon: const Icon(Icons.arrow_back_ios_new_rounded, size: IconSizes.compact),
                      tooltip: 'Back',
                      onPressed: () => Navigator.of(context).pop(),
                    ),
                  ),
                  middle: item == null ? null : _Title(item: item),
                  trailing: item == null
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
                                  tooltip: 'Favorite',
                                  onPressed: () => onMark(item, Mark.favorite, on: !marked(item, Mark.favorite)),
                                ),
                              _More(item: item, hidden: hidden, onInfo: onInfo),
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

/// Where it was taken over the date and time, or without a place, the date over the time.
class _Title extends ConsumerWidget {
  const _Title({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    final palette = context.palette;
    final city = ref.watch(viewerItemProvider(item.id).select((i) => i.value?.details?.place?.city));
    final date = dayTitle(item.capturedAt, thisYear: DateTime.now().year);
    final time = formatTime(item.capturedAt);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Text(
          city ?? date,
          style: text.titleSmall?.merge(context.textStyles.strong).copyWith(color: palette.onMedia),
          overflow: TextOverflow.ellipsis,
        ),
        Text(
          city == null ? time : '$date · $time',
          style: text.labelSmall?.copyWith(color: palette.onMediaMuted),
          overflow: TextOverflow.ellipsis,
        ),
      ],
    );
  }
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
      tooltip: playing ? 'Stop motion' : 'Play motion',
      onPressed: clip == null ? null : () => playing ? motion.stop() : motion.play(item.id),
    );
  }
}

/// ⋮: Info, Add to album and Save (not on Hidden), and Repair.
class _More extends ConsumerWidget {
  const _More({required this.item, required this.hidden, required this.onInfo});

  final MediaItem item;
  final bool hidden;
  final VoidCallback onInfo;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    PopupMenuItem<void> entry(IconData icon, String label, VoidCallback onTap) => PopupMenuItem(
      onTap: onTap,
      child: Row(
        children: [
          Icon(icon, size: IconSizes.compact),
          const SizedBox(width: Space.m),
          Text(label),
        ],
      ),
    );
    return PopupMenuButton<void>(
      icon: const Icon(Icons.more_vert_rounded),
      tooltip: 'More',
      itemBuilder: (_) => [
        entry(Icons.info_outline_rounded, 'Info', onInfo),
        if (!hidden) entry(Icons.add_rounded, 'Add to album', () => addToAlbum(context, ref, {item.id})),
        if (!hidden)
          entry(Icons.save_alt_rounded, 'Save', () => saveItems(context, ref, {item.id}, showsProgress: true)),
        entry(
          Icons.build_outlined,
          'Repair…',
          () => showRepairSheet(context, target: ItemsTarget({item.id}), title: 'Repair'),
        ),
      ],
    );
  }
}

/// A soft charcoal pill over the photo for the top bar's buttons; one button in it
/// makes a circle.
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
