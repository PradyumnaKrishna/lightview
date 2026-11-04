// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:go_router/go_router.dart';

import '../domain/models/scope.dart';
import '../presentation/library/album_page.dart';
import '../presentation/library/albums_page.dart';
import '../presentation/library/folders_page.dart';
import '../presentation/library/hidden_page.dart';
import '../presentation/library/item_grid_page.dart';
import '../presentation/library/library_strings.dart';
import '../presentation/pages/kit/kit_page.dart';
import '../presentation/pages/library_page.dart';
import '../presentation/pages/photos_page.dart';
import '../presentation/shell/home_shell.dart';
import '../presentation/viewer/viewer_page.dart';
import 'routes.dart';

/// The app's routes: the home tabs in a shell that keeps each tab's state, and pages pushed over them.
GoRouter appRouter() => GoRouter(
  initialLocation: Routes.photos,
  routes: [
    StatefulShellRoute.indexedStack(
      builder: (context, state, shell) => HomeShell(shell: shell),
      branches: [
        StatefulShellBranch(
          routes: [GoRoute(path: Routes.photos, builder: (_, _) => const PhotosPage())],
        ),
        StatefulShellBranch(
          routes: [GoRoute(path: Routes.library, builder: (_, _) => const LibraryPage())],
        ),
      ],
    ),
    // Pages over the tabs cover the pill.
    GoRoute(
      path: Routes.favorites,
      builder: (_, _) => const ItemGridPage(
        scope: favoritesScope,
        title: LibraryStrings.favorites,
        emptyTitle: LibraryStrings.noFavorites,
        emptyMessage: LibraryStrings.noFavoritesMessage,
      ),
    ),
    GoRoute(
      path: Routes.archive,
      builder: (_, _) => const ItemGridPage(
        scope: archivedScope,
        title: LibraryStrings.archive,
        emptyTitle: LibraryStrings.noArchive,
        emptyMessage: LibraryStrings.noArchiveMessage,
      ),
    ),
    GoRoute(path: Routes.hidden, builder: (_, _) => const HiddenPage()),
    GoRoute(path: Routes.albums, builder: (_, _) => const AlbumsPage()),
    GoRoute(
      path: Routes.albumPath,
      builder: (_, state) => AlbumPage(id: state.pathParameters['id']!),
    ),
    GoRoute(
      path: Routes.folders,
      builder: (_, state) => FoldersPage(path: state.uri.queryParameters['path'] ?? ''),
    ),
    // Over the shell, so the viewer is full screen; it fades in over the grid.
    GoRoute(
      path: Routes.viewer,
      pageBuilder: (_, state) => CustomTransitionPage(
        opaque: false,
        child: ViewerPage(
          id: state.pathParameters['id']!,
          // A position that is not a number opens nothing: the viewer checks the range.
          at: int.tryParse(state.uri.queryParameters['at'] ?? '') ?? -1,
          scope: decodeScope(state.uri.queryParameters['scope']),
        ),
        transitionsBuilder: (_, animation, _, child) => FadeTransition(opacity: animation, child: child),
      ),
    ),
    if (kDebugMode) GoRoute(path: Routes.kit, builder: (_, _) => const KitPage()),
  ],
);
