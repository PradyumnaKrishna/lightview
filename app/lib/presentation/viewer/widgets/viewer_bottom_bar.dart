// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../providers/engine_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/icon_action.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../choices/choice_actions.dart';
import '../viewer_state.dart';
import 'viewer_top_bar.dart';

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
                          originalBytes: ref.read(viewerItemProvider(item.id)).value?.details?.sizeBytes,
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
