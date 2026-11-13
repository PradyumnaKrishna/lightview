// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../domain/models/repair.dart';
import '../../../providers/engine_providers.dart';
import '../../../ui/components/icon_action.dart';
import '../../../ui/components/progress_line.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../../ui/typography.dart';
import '../../choices/choice_actions.dart';
import '../../repair/repair_sheet.dart';
import '../../repair/repair_strings.dart';
import '../../timeline/timeline_strings.dart';
import '../viewer_state.dart';
import '../viewer_strings.dart';
import 'read_progress.dart';

/// Whether [item] is [mark]ed, counting marks set in the viewer and not yet applied.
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

  /// The item is hidden: it is never shared or added to an album.
  final bool hidden;
  final MarkedOf marked;
  final SetMark onMark;
  final VoidCallback onInfo;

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

/// The download bar while the item's preview downloads as it opens; built only then, so
/// the engine pushes no activity the rest of the time. An original's download, for
/// itself, a share or a save, shows in the pill instead: one place per download.
class _Downloading extends ConsumerWidget {
  const _Downloading({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final id = item.id;
    final exporting = ref.watch(exportingProvider.select((exports) => exports.containsKey(id)));
    return ref.watch(openedProvider(id)).isLoading && !exporting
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
    final city = ref.watch(itemDetailsProvider(item.id)).value?.place?.city;
    final date = TimelineStrings.day(item.capturedAt, thisYear: DateTime.now().year);
    final time = ViewerStrings.time(item.capturedAt);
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

/// Play motion: on as soon as the item is known to move, playable once its clip is.
class _MotionButton extends ConsumerWidget {
  const _MotionButton({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final clip = switch (ref.watch(openedProvider(item.id)).value) {
      OpenedPhoto(:final motionUri) => motionUri,
      _ => null,
    };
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
          () => showRepairSheet(context, target: ItemsTarget({item.id}), title: RepairStrings.repair),
        ),
      ],
    );
  }
}

/// Share (not for a hidden item), Hide or Unhide, Archive or Unarchive (not for a hidden
/// item) and, for photos, Original, solid once the original shows.
class ViewerBottomBar extends ConsumerWidget {
  const ViewerBottomBar({super.key, required this.item, required this.marked, required this.onMark});

  final MediaItem? item;
  final MarkedOf marked;
  final SetMark onMark;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = this.item;
    final hidden = item != null && marked(item, Mark.hidden);
    final archived = item != null && marked(item, Mark.archived);
    final palette = context.palette;
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.bottomCenter,
          end: Alignment.topCenter,
          colors: [palette.scrim, palette.scrim.withValues(alpha: 0)],
        ),
      ),
      child: SafeArea(
        top: false,
        child: Padding(
          padding: const EdgeInsets.only(top: Space.l, bottom: Space.xs),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.spaceEvenly,
            children: [
              if (!hidden)
                IconAction(
                  icon: Icons.share_rounded,
                  label: 'Share',
                  // A video has no preview to share: its original goes, without asking.
                  onPressed: item == null
                      ? null
                      : () => shareItems(
                          context,
                          ref,
                          {item.id},
                          originals: item.kind == MediaKind.video ? true : null,
                          originalBytes: ref.read(itemDetailsProvider(item.id)).value?.sizeBytes,
                          showsProgress: true,
                        ),
                  color: palette.onMedia,
                ),
              IconAction(
                icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
                label: hidden ? 'Unhide' : 'Hide',
                onPressed: item == null ? null : () => onMark(item, Mark.hidden, on: !hidden),
                color: palette.onMedia,
              ),
              if (!hidden)
                IconAction(
                  icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
                  label: archived ? 'Unarchive' : 'Archive',
                  onPressed: item == null ? null : () => onMark(item, Mark.archived, on: !archived),
                  color: palette.onMedia,
                ),
              if (item?.kind == MediaKind.photo) _OriginalButton(item: item!),
            ],
          ),
        ),
      ),
    );
  }
}

class _OriginalButton extends ConsumerWidget {
  const _OriginalButton({required this.item});

  final MediaItem item;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final asked = ref.watch(originalAskedProvider.select((ids) => ids.contains(item.id)));
    final shown = asked && ref.watch(originalProvider(item.id)).value is OpenedPhoto;
    return IconAction(
      icon: shown ? Icons.hd_rounded : Icons.hd_outlined,
      label: 'Original',
      onPressed: () => ref.read(originalAskedProvider.notifier).ask(item.id),
      color: context.palette.onMedia,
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
        // Off actions stay visible on the dark pill.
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
