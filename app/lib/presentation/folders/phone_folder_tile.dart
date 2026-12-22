// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../timeline/phone_thumbnail.dart';
import '../timeline/timeline_thumbnails.dart';
import 'folders_text.dart';

/// One of the phone's folders, as its own gallery shows them: its newest photo, name and count. A hidden one
/// is dimmed. While [choosing], it carries a tick for whether it shows in the timeline, and a tap flips it.
class PhoneFolderTile extends ConsumerStatefulWidget {
  const PhoneFolderTile({super.key, required this.folderId, required this.folder, this.choosing = false});

  final int folderId;
  final Subfolder folder;
  final bool choosing;

  @override
  ConsumerState<PhoneFolderTile> createState() => _PhoneFolderTileState();
}

class _PhoneFolderTileState extends ConsumerState<PhoneFolderTile> {
  /// The visibility asked for, shown until the folders load again with it; null shows theirs.
  bool? _asked;
  bool _busy = false;

  @override
  void didUpdateWidget(PhoneFolderTile old) {
    super.didUpdateWidget(old);
    if (_asked != null && (widget.folder.shown == _asked || (!_busy && widget.folder.shown != old.folder.shown))) {
      _asked = null;
    }
  }

  Future<void> _toggle() async {
    if (_busy) return;
    final shown = !(_asked ?? widget.folder.shown);
    final l10n = context.l10n;
    setState(() {
      _asked = shown;
      _busy = true;
    });
    final ShowSubfolderResult result;
    try {
      result = await ref
          .read(libraryFoldersProvider.notifier)
          .showSubfolder(widget.folderId, widget.folder.path, shown: shown);
    } on PlatformException {
      if (!mounted) return;
      setState(() {
        _asked = null;
        _busy = false;
      });
      showToast(context, shown ? l10n.foldersCouldntShow : l10n.foldersCouldntHide, kind: ToastKind.error);
      return;
    }
    if (result != ShowSubfolderResult.done && mounted) {
      setState(() => _asked = null);
      showToast(
        context,
        result == ShowSubfolderResult.notFound ? l10n.foldersRemovedFromLibrary : l10n.foldersNoLongerInDrive,
        kind: ToastKind.error,
      );
    }
    if (mounted) setState(() => _busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final l10n = context.l10n;
    final folder = widget.folder;
    final shown = _asked ?? folder.shown;
    final cover = folder.coverId;
    final contents = shown
        ? folderContentsText(l10n, photos: folder.photos, videos: folder.videos, folders: 0)
        : l10n.foldersHiddenHere;
    void open() => widget.choosing ? _toggle() : context.push(Routes.cloudSubfolder(widget.folderId, folder.path));
    return Semantics(
      button: true,
      checked: widget.choosing ? shown : null,
      excludeSemantics: true,
      label: '${folder.name}, $contents',
      onTap: open,
      child: InkWell(
        onTap: open,
        borderRadius: const BorderRadius.all(Radius.circular(Radii.m)),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            AspectRatio(
              aspectRatio: 1,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  ClipRRect(
                    borderRadius: const BorderRadius.all(Radius.circular(Radii.m)),
                    child: Opacity(
                      opacity: shown ? 1 : Opacities.disabled,
                      child: ColoredBox(
                        color: palette.placeholder,
                        child: cover == null
                            ? Icon(shown ? Icons.folder_outlined : Icons.visibility_off_outlined, color: palette.muted)
                            : Image(
                                image: PhoneThumbnail(
                                  cover,
                                  thumbnailShortSide,
                                  ref.read(libraryClientProvider).phoneThumbnail,
                                ),
                                fit: BoxFit.cover,
                                filterQuality: FilterQuality.low,
                                errorBuilder: (_, _, _) => Icon(Icons.folder_outlined, color: palette.muted),
                              ),
                      ),
                    ),
                  ),
                  if (widget.choosing)
                    Positioned(
                      left: Space.xs,
                      top: Space.xs,
                      child: SelectionTick(selected: shown),
                    ),
                ],
              ),
            ),
            const SizedBox(height: Space.xs),
            Text(
              folder.name,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.titleSmall,
            ),
            Text(contents, maxLines: 1, overflow: TextOverflow.ellipsis, style: context.textStyles.muted),
          ],
        ),
      ),
    );
  }
}
