// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../routing/routes.dart';
import '../../ui/components/library_tile.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/tokens.dart';
import '../library/library_strings.dart';

/// The Library tab: the collections, as a grid of tiles. Its status
/// cards come with the engine's status stream; Cloud folders, Library health and Settings
/// later, until then muted.
class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key});

  @override
  Widget build(BuildContext context) {
    final tiles = [
      LibraryTile(
        icon: Icons.favorite_border,
        label: LibraryStrings.favorites,
        onTap: () => context.push(Routes.favorites),
      ),
      LibraryTile(
        icon: Icons.archive_outlined,
        label: LibraryStrings.archive,
        onTap: () => context.push(Routes.archive),
      ),
      LibraryTile(
        icon: Icons.visibility_off_outlined,
        label: LibraryStrings.hidden,
        onTap: () => context.push(Routes.hidden),
      ),
      LibraryTile(
        icon: Icons.photo_album_outlined,
        label: LibraryStrings.albums,
        onTap: () => context.push(Routes.albums),
      ),
      LibraryTile(
        icon: Icons.folder_outlined,
        label: LibraryStrings.folders,
        detail: LibraryStrings.foldersDetail,
        onTap: () => context.push(Routes.folder('')),
      ),
      const LibraryTile(
        icon: Icons.cloud_outlined,
        label: LibraryStrings.cloudFolders,
        detail: LibraryStrings.later,
        onTap: null,
      ),
      const LibraryTile(
        icon: Icons.health_and_safety_outlined,
        label: LibraryStrings.health,
        detail: LibraryStrings.later,
        onTap: null,
      ),
      const LibraryTile(
        icon: Icons.settings_outlined,
        label: LibraryStrings.settings,
        detail: LibraryStrings.later,
        onTap: null,
      ),
    ];
    return PageScaffold(
      title: LibraryStrings.title,
      body: CustomScrollView(
        slivers: [
          SliverPadding(
            padding: const EdgeInsets.all(Space.l),
            sliver: SliverGrid(
              gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: 2,
                mainAxisSpacing: Space.m,
                crossAxisSpacing: Space.m,
                // Tall enough for the icon and two lines at the user's text size, at any width.
                mainAxisExtent: 2 * Space.l + IconSizes.regular + Space.s + MediaQuery.textScalerOf(context).scale(40),
              ),
              delegate: SliverChildListDelegate(tiles),
            ),
          ),
          if (kDebugMode)
            SliverToBoxAdapter(
              child: ListRow(title: 'Components', icon: Icons.widgets_outlined, onTap: () => context.push(Routes.kit)),
            ),
        ],
      ),
    );
  }
}
