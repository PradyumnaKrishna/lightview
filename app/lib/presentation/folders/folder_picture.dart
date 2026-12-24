// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/engine_providers.dart';
import '../../ui/palette.dart';
import '../timeline/phone_thumbnail.dart';
import '../timeline/timeline_thumbnails.dart';

/// A folder's newest photo, filling its tile; an icon until one has a thumbnail.
class FolderPicture extends ConsumerWidget {
  const FolderPicture(this.cover, {super.key});

  final FolderCover? cover;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final icon = Icon(Icons.folder_outlined, color: palette.muted);
    return ColoredBox(
      color: palette.placeholder,
      child: switch (cover) {
        null => icon,
        (:final itemId, :final thumbnailPath) => Image(
          image: thumbnailPath == null
              ? PhoneThumbnail(itemId, thumbnailShortSide, ref.read(libraryClientProvider).phoneThumbnail)
              : FileImage(File(thumbnailPath)),
          fit: BoxFit.cover,
          filterQuality: FilterQuality.medium,
          errorBuilder: (_, _, _) => icon,
        ),
      },
    );
  }
}
