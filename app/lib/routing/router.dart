// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:go_router/go_router.dart';

import '../domain/models/health.dart';
import '../domain/models/scope.dart';
import '../domain/models/smart_features.dart';
import '../presentation/activity/activity_page.dart';
import '../presentation/folders/add_folder_page.dart';
import '../presentation/folders/cloud_folder_page.dart';
import '../presentation/folders/cloud_folders_page.dart';
import '../presentation/health/checks_page.dart';
import '../presentation/health/gone_page.dart';
import '../presentation/health/health_page.dart';
import '../presentation/health/problem_group_page.dart';
import '../presentation/library/album_page.dart';
import '../presentation/library/albums_page.dart';
import '../presentation/library/hidden_page.dart';
import '../presentation/library/item_grid_page.dart';
import '../presentation/onboarding/first_run_page.dart';
import '../presentation/pages/kit/kit_page.dart';
import '../presentation/pages/library_page.dart';
import '../presentation/pages/photos_page.dart';
import '../presentation/people/cover_page.dart';
import '../presentation/people/edit_faces_page.dart';
import '../presentation/people/hide_people_page.dart';
import '../presentation/people/merge_page.dart';
import '../presentation/people/people_page.dart';
import '../presentation/people/person_page.dart';
import '../presentation/people/review_page.dart';
import '../presentation/people/split_page.dart';
import '../presentation/people/whos_who_page.dart';
import '../presentation/search/search_page.dart';
import '../presentation/settings/about_page.dart';
import '../presentation/settings/backup_page.dart';
import '../presentation/settings/data_battery_page.dart';
import '../presentation/settings/devices_page.dart';
import '../presentation/settings/settings_page.dart';
import '../presentation/settings/storage_page.dart';
import '../presentation/shell/home_shell.dart';
import '../presentation/smart_features/smart_feature_page.dart';
import '../presentation/smart_features/smart_features_page.dart';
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
        title: 'Favorites',
        emptyTitle: 'No favorites yet',
        emptyMessage: 'Tap the heart on a photo to add it here.',
      ),
    ),
    GoRoute(
      path: Routes.archive,
      builder: (_, _) => const ItemGridPage(
        scope: archivedScope,
        title: 'Archive',
        emptyTitle: 'Nothing archived',
        emptyMessage: 'Archived photos leave the timeline but stay in folders, albums and search.',
      ),
    ),
    GoRoute(path: Routes.search, builder: (_, _) => const SearchPage()),
    GoRoute(path: Routes.activity, builder: (_, _) => const ActivityPage()),
    GoRoute(path: Routes.firstRun, builder: (_, _) => const FirstRunPage()),
    GoRoute(
      path: Routes.cloudFolders,
      builder: (_, _) => const CloudFoldersPage(),
      routes: [
        GoRoute(path: 'add', builder: (_, _) => const AddFolderPage()),
        GoRoute(
          path: 'folder/:id',
          builder: (_, state) => CloudFolderPage(id: int.tryParse(state.pathParameters['id']!)),
          routes: [
            GoRoute(
              path: 'sub',
              builder: (_, state) => CloudFolderPage(
                id: int.tryParse(state.pathParameters['id']!),
                path: state.uri.queryParameters['path'] ?? '',
              ),
            ),
          ],
        ),
        GoRoute(
          path: 'reconnect/:id',
          builder: (_, state) => AddFolderPage(
            reconnect: (id: int.parse(state.pathParameters['id']!), name: state.uri.queryParameters['name'] ?? ''),
          ),
        ),
      ],
    ),
    GoRoute(
      path: Routes.health,
      builder: (_, _) => const HealthPage(),
      routes: [
        GoRoute(path: 'checks', builder: (_, _) => const ChecksPage()),
        // Before ':group', which would take its name.
        GoRoute(
          path: 'gone',
          builder: (_, state) => GonePage(folderId: int.tryParse(state.uri.queryParameters['folder'] ?? '')),
        ),
        GoRoute(
          path: ':group',
          builder: (_, state) => ProblemGroupPage(group: ProblemGroup.values.byName(state.pathParameters['group']!)),
        ),
      ],
    ),
    GoRoute(
      path: Routes.settings,
      builder: (_, _) => const SettingsPage(),
      routes: [
        GoRoute(path: 'backup', builder: (_, _) => const BackupPage()),
        GoRoute(path: 'data', builder: (_, _) => const DataBatteryPage()),
        GoRoute(path: 'devices', builder: (_, _) => const DevicesPage()),
        GoRoute(path: 'storage', builder: (_, _) => const StoragePage()),
        GoRoute(path: 'about', builder: (_, _) => const AboutPage()),
        GoRoute(
          path: 'smart-features',
          builder: (_, _) => const SmartFeaturesPage(),
          routes: [
            GoRoute(
              path: ':feature',
              // A feature this build doesn't know (an old link) shows the list.
              builder: (_, state) => switch (Feature.values.asNameMap()[state.pathParameters['feature']]) {
                final feature? => SmartFeaturePage(feature: feature),
                null => const SmartFeaturesPage(),
              },
            ),
          ],
        ),
      ],
    ),
    GoRoute(path: Routes.hidden, builder: (_, _) => const HiddenPage()),
    GoRoute(
      path: Routes.people,
      builder: (_, _) => const PeoplePage(),
      routes: [
        GoRoute(path: 'hide', builder: (_, _) => const HidePeoplePage()),
        GoRoute(path: 'all', builder: (_, _) => const PeoplePage(all: true)),
        GoRoute(path: 'whos-who', builder: (_, _) => const WhosWhoPage()),
        GoRoute(path: 'merge', builder: (_, _) => const MergePage()),
      ],
    ),
    // Not under People: a person opens from Library, Search and the viewer too, and back
    // returns there.
    GoRoute(
      path: '/person/:id',
      // Keyed by the person, so moving to a group's new ID builds the page afresh.
      builder: (_, state) => PersonPage(key: ValueKey(state.pathParameters['id']), id: state.pathParameters['id']!),
      routes: [
        GoRoute(
          path: 'merge',
          builder: (_, state) => MergePage(into: state.pathParameters['id']),
        ),
        GoRoute(
          path: 'review',
          builder: (_, state) => ReviewPage(id: state.pathParameters['id']!),
        ),
        GoRoute(
          path: 'split',
          builder: (_, state) => SplitPage(id: state.pathParameters['id']!),
        ),
        GoRoute(
          path: 'cover',
          builder: (_, state) => CoverPage(id: state.pathParameters['id']!),
        ),
      ],
    ),
    GoRoute(
      path: '/faces/:id',
      builder: (_, state) => EditFacesPage(itemId: state.pathParameters['id']!),
    ),
    GoRoute(path: Routes.albums, builder: (_, _) => const AlbumsPage()),
    GoRoute(
      path: Routes.albumPath,
      builder: (_, state) => AlbumPage(id: state.pathParameters['id']!),
    ),
    // Over the shell, so the viewer is full screen; it fades in over the grid.
    GoRoute(
      path: Routes.viewer,
      pageBuilder: (_, state) => CustomTransitionPage(
        opaque: false,
        // Without a position, the item alone; a position that is not a number opens
        // nothing: the viewer checks the range.
        child: switch (state.uri.queryParameters['at']) {
          null => ViewerPage.single(id: state.pathParameters['id']!),
          final at => ViewerPage(
            id: state.pathParameters['id']!,
            at: int.tryParse(at) ?? -1,
            scope: decodeScope(state.uri.queryParameters['scope']),
          ),
        },
        transitionsBuilder: (_, animation, _, child) => FadeTransition(opacity: animation, child: child),
      ),
    ),
    if (kDebugMode) GoRoute(path: Routes.kit, builder: (_, _) => const KitPage()),
  ],
);
