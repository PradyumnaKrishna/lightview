// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/drive_folders.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/media_tile.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../timeline/phone_thumbnail.dart';
import '../timeline/timeline_thumbnails.dart';
import 'folders_text.dart';

/// One of the phone's folders, as its own gallery shows them: its newest photo, name and count. A hidden one
/// is dimmed. While [choosing], it carries a tick for whether it shows in the timeline, and a tap flips it.
class PhoneFolderTile extends ConsumerWidget {
  const PhoneFolderTile({super.key, required this.folderId, required this.folder, this.choosing = false});

  final int folderId;
  final Subfolder folder;
  final bool choosing;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final l10n = context.l10n;
    final cover = folder.coverId;
    final contents = folder.shown
        ? folderContentsText(l10n, photos: folder.photos, videos: folder.videos, folders: 0)
        : l10n.foldersHiddenHere;
    void open() => choosing
        ? ref.read(libraryFoldersProvider.notifier).showSubfolder(folderId, folder.path, shown: !folder.shown)
        : context.push(Routes.cloudSubfolder(folderId, folder.path));
    return Semantics(
      button: true,
      checked: choosing ? folder.shown : null,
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
                      opacity: folder.shown ? 1 : Opacities.disabled,
                      child: ColoredBox(
                        color: palette.placeholder,
                        child: cover == null
                            ? Icon(
                                folder.shown ? Icons.folder_outlined : Icons.visibility_off_outlined,
                                color: palette.muted,
                              )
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
                  if (choosing)
                    Positioned(
                      left: Space.xs,
                      top: Space.xs,
                      child: SelectionTick(selected: folder.shown),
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
