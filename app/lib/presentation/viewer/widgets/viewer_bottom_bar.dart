// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../../domain/models/mark.dart';
import '../../../domain/models/media_item.dart';
import '../../../domain/models/opened.dart';
import '../../../domain/models/trash_move.dart';
import '../../../l10n/l10n.dart';
import '../../../providers/engine_providers.dart';
import '../../../providers/viewer_providers.dart';
import '../../../ui/components/icon_action.dart';
import '../../../ui/components/overflow_menu.dart';
import '../../../ui/palette.dart';
import '../../../ui/tokens.dart';
import '../../choices/choice_actions.dart';
import '../../repair/repair_sheet.dart';
import '../viewer_state.dart';
import 'viewer_top_bar.dart';

class ViewerBottomBar extends ConsumerWidget {
  const ViewerBottomBar({
    super.key,
    required this.item,
    required this.marked,
    required this.onMark,
    required this.onInfo,
  });

  final MediaItem? item;
  final MarkedOf marked;
  final SetMark onMark;
  final VoidCallback onInfo;

  static const double _slot = 72;

  /// Above the system's bar: its padding around one [IconAction] of an icon and a one-line label.
  static const double height = Space.l + Space.s + IconSizes.regular + Space.xs + _labelLine + Space.s + Space.xs;

  static const double _labelLine = 16;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final item = this.item;
    final palette = context.palette;
    final (:quick, :more) = item == null
        ? (quick: const <MenuEntry>[], more: const <MenuEntry>[])
        : _actions(context, ref, item);
    Widget slot(Widget child) => Expanded(child: Center(child: child));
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
          child: LayoutBuilder(
            builder: (context, space) {
              final slots = math.max(1, space.maxWidth ~/ _slot);
              final shown = more.isEmpty && quick.length <= slots ? quick.length : math.min(quick.length, slots - 1);
              final rest = [...quick.skip(shown), ...more];
              return Row(
                children: [
                  for (final a in quick.take(shown))
                    slot(IconAction(icon: a.icon, label: a.label, onPressed: a.onTap, color: palette.onMedia)),
                  if (rest.isNotEmpty)
                    slot(
                      OverflowMenu(
                        entries: rest,
                        trigger: (open) => IconAction(
                          icon: Icons.more_horiz_rounded,
                          label: context.l10n.commonMore,
                          onPressed: open,
                          color: palette.onMedia,
                        ),
                      ),
                    ),
                ],
              );
            },
          ),
        ),
      ),
    );
  }

  /// [quick] in the order they claim the bar's places, what doesn't fit going to More; [more] is always
  /// in More. What is in Android's trash can only be restored or deleted. Hidden items are
  /// neither shared, saved to Downloads nor archived, and a phone item has no Repair: its repairs
  /// re-derive from kept data, or download a preview, and the phone keeps neither for its own.
  ({List<MenuEntry> quick, List<MenuEntry> more}) _actions(BuildContext context, WidgetRef ref, MediaItem item) {
    final l10n = context.l10n;
    // The viewer leaves once one has gone.
    VoidCallback move(TrashMove move) => () async {
      if (await moveToTrash(context, ref, {item.id}, move: move) > 0 && context.mounted) Navigator.of(context).pop();
    };
    if (item.trashedUntil != null) {
      return (
        quick: [
          (icon: Icons.restore_rounded, label: l10n.trashRestore, onTap: move(TrashMove.restore)),
          (icon: Icons.delete_outline_rounded, label: l10n.commonDelete, onTap: move(TrashMove.delete)),
        ],
        more: const [],
      );
    }
    final hidden = marked(item, Mark.hidden);
    final archived = marked(item, Mark.archived);
    final onPhone = item.onPhone;
    final drivePhoto = item.kind == MediaKind.photo && !onPhone;
    final quick = <MenuEntry>[
      if (!hidden)
        (
          icon: Icons.share_rounded,
          label: l10n.commonShare,
          // A video has no preview to share, and a phone item is shown from its original: the original
          // goes, without asking.
          onTap: () => shareItems(
            context,
            ref,
            {item.id},
            originals: item.kind == MediaKind.video || onPhone ? true : null,
            originalBytes: ref.read(viewerItemProvider(item.id)).value?.details?.sizeBytes,
            showsProgress: true,
          ),
        ),
      if (hidden)
        (icon: Icons.visibility_outlined, label: l10n.commonUnhide, onTap: () => onMark(item, Mark.hidden, on: false))
      else ...[
        (icon: Icons.visibility_off_outlined, label: l10n.commonHide, onTap: () => onMark(item, Mark.hidden, on: true)),
        // The phone's own go to Android's trash, not the Archive.
        if (onPhone)
          (icon: Icons.delete_outline_rounded, label: l10n.commonTrash, onTap: move(TrashMove.toTrash))
        else
          (
            icon: archived ? Icons.unarchive_outlined : Icons.archive_outlined,
            label: archived ? l10n.commonUnarchive : l10n.commonArchive,
            onTap: () => onMark(item, Mark.archived, on: !archived),
          ),
      ],
      if (drivePhoto) _original(context, ref, item),
      (icon: Icons.info_outline_rounded, label: l10n.viewerInfo, onTap: onInfo),
    ];
    final more = <MenuEntry>[
      if (!hidden && !onPhone)
        (
          icon: Icons.download_rounded,
          label: l10n.viewerDownload,
          onTap: () => saveItems(context, ref, {item.id}, showsProgress: true),
        ),
      if (!onPhone)
        (
          icon: Icons.build_outlined,
          label: l10n.viewerRepair,
          onTap: () => showRepairSheet(context, ref, itemIds: {item.id}, title: l10n.viewerRepair),
        ),
    ];
    return (quick: quick, more: more);
  }

  MenuEntry _original(BuildContext context, WidgetRef ref, MediaItem item) {
    final asked = ref.watch(originalAskedProvider.select((ids) => ids.contains(item.id)));
    final shown = asked && ref.watch(originalProvider(item.id)).value is OpenedPhoto;
    return (
      icon: shown ? Icons.hd_rounded : Icons.hd_outlined,
      label: context.l10n.viewerOriginal,
      onTap: () => ref.read(originalAskedProvider.notifier).ask(item.id),
    );
  }
}
