// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/engine_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/icon_action.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../choices/choice_actions.dart';
import '../viewer_state.dart';
import 'viewer_top_bar.dart';

class ViewerBottomBar extends ConsumerWidget {
  const ViewerBottomBar({super.key, required this.item, required this.marked, required this.onMark});

  final MediaItem? item;
  final MarkedOf marked;
  final SetMark onMark;

  /// Above the system's bar: its padding around one [IconAction] of an icon and a one-line label.
  static const double height = Space.l + Space.s + IconSizes.regular + Space.xs + _labelLine + Space.s + Space.xs;

  static const double _labelLine = 16;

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
                  label: context.l10n.commonShare,
                  // A video has no preview to share, and a phone item is shown from its original: the original
                  // goes, without asking.
                  onPressed: item == null
                      ? null
                      : () => shareItems(
                          context,
                          ref,
                          {item.id},
                          originals: item.kind == MediaKind.video || item.onPhone ? true : null,
                          originalBytes: ref.read(viewerItemProvider(item.id)).value?.details?.sizeBytes,
                          showsProgress: true,
                        ),
                  color: palette.onMedia,
                ),
              IconAction(
                icon: hidden ? Icons.visibility_outlined : Icons.visibility_off_outlined,
                label: hidden ? context.l10n.commonUnhide : context.l10n.commonHide,
                onPressed: item == null ? null : () => onMark(item, Mark.hidden, on: !hidden),
                color: palette.onMedia,
              ),
              // The phone's own go to Android's trash, not the Archive; the viewer leaves once one has gone.
              if (!hidden && item != null && item.onPhone)
                IconAction(
                  icon: Icons.delete_outline_rounded,
                  label: context.l10n.commonMoveToTrash,
                  onPressed: () async {
                    if (await moveToTrash(context, ref, {item.id}) > 0 && context.mounted) Navigator.of(context).pop();
                  },
                  color: palette.onMedia,
                )
              else if (!hidden)
                IconAction(
                  icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
                  label: archived ? context.l10n.commonUnarchive : context.l10n.commonArchive,
                  onPressed: item == null ? null : () => onMark(item, Mark.archived, on: !archived),
                  color: palette.onMedia,
                ),
              if (item != null && item.kind == MediaKind.photo && !item.onPhone) _OriginalButton(item: item),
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
      label: context.l10n.viewerOriginal,
      onPressed: () => ref.read(originalAskedProvider.notifier).ask(item.id),
      color: context.palette.onMedia,
    );
  }
}
