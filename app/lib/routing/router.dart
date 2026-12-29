// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:go_router/go_router.dart';

import '../domain/models/health.dart';
import '../domain/models/scope.dart';
import '../domain/models/search_query.dart';
import '../domain/models/smart_features.dart';
import '../l10n/l10n.dart';
import '../presentation/activity/activity_page.dart';
import '../presentation/folders/add_folder_page.dart';
import '../presentation/folders/cloud_folder_page.dart';
import '../presentation/folders/cloud_folders_page.dart';
import '../presentation/health/checks_page.dart';
import '../presentation/health/gone_page.dart';
import '../presentation/health/health_page.dart';
import '../presentation/health/problem_group_page.dart';
import '../presentation/library/hidden_page.dart';
import '../presentation/library/item_grid_page.dart';
import '../presentation/onboarding/first_run_page.dart';
import '../presentation/onboarding/phone_photos.dart';
import '../presentation/pages/kit/kit_page.dart';
import '../presentation/pages/library_page.dart';
import '../presentation/pages/photos_page.dart';
import '../presentation/people/cover_page.dart';
import '../presentation/people/hide_people_page.dart';
import '../presentation/people/merge_page.dart';
import '../presentation/people/people_page.dart';
import '../presentation/people/person_page.dart';
import '../presentation/people/review_page.dart';
import '../presentation/search/search_page.dart';
import '../presentation/settings/about_page.dart';
import '../presentation/settings/backup_page.dart';
import '../presentation/settings/data_battery_page.dart';
import '../presentation/settings/devices_page.dart';
import '../presentation/settings/google_client_page.dart';
import '../presentation/settings/settings_page.dart';
import '../presentation/settings/storage_page.dart';
import '../presentation/shell/home_shell.dart';
import '../presentation/smart_features/smart_feature_page.dart';
import '../presentation/smart_features/smart_features_page.dart';
import '../presentation/viewer/viewer_page.dart';
import '../ui/page_motion.dart';
import 'routes.dart';

/// For the pages with a close button.
GoRouterPageBuilder _rising(GoRouterWidgetBuilder page) =>
    (context, state) => RisePage(key: state.pageKey, child: page(context, state));

GoRouter appRouter() => GoRouter(
  initialLocation: Routes.photos,
  routes: [
    StatefulShellRoute(
      builder: (context, state, shell) => HomeShell(shell: shell),
      navigatorContainerBuilder: (_, shell, children) => TabPages(index: shell.currentIndex, children: children),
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
      builder: (context, _) => ItemGridPage(
        scope: favoritesScope,
        title: context.l10n.libraryFavorites,
        emptyTitle: context.l10n.libraryFavoritesEmptyTitle,
        emptyMessage: context.l10n.libraryFavoritesEmptyMessage,
      ),
    ),
    GoRoute(
      path: Routes.trash,
      builder: (context, _) => ItemGridPage(
        scope: trashScope,
        title: context.l10n.trashTitle,
        emptyTitle: context.l10n.trashEmptyTitle,
        emptyMessage: context.l10n.trashEmptyMessage,
      ),
    ),
    GoRoute(
      path: Routes.archive,
      builder: (context, _) => ItemGridPage(
        scope: archivedScope,
        title: context.l10n.libraryArchive,
        emptyTitle: context.l10n.libraryArchiveEmptyTitle,
        emptyMessage: context.l10n.libraryArchiveEmptyMessage,
      ),
    ),
    GoRoute(
      path: Routes.search,
      builder: (_, state) => SearchPage(start: state.extra as Pick?),
    ),
    GoRoute(path: Routes.activity, builder: (_, _) => const ActivityPage()),
    GoRoute(path: Routes.firstRun, builder: (_, _) => const FirstRunPage()),
    GoRoute(path: Routes.phonePhotos, builder: (_, _) => const PhonePhotosPage()),
    GoRoute(
      path: Routes.cloudFolders,
      builder: (_, _) => const CloudFoldersPage(),
      routes: [
        GoRoute(
          path: Routes.addFolderPattern,
          pageBuilder: _rising((_, state) => AddFolderPage(account: state.uri.queryParameters['account'])),
        ),
        GoRoute(
          path: Routes.cloudFolderPattern,
          builder: (_, state) => CloudFolderPage(id: int.tryParse(state.pathParameters['id']!)),
          routes: [
            GoRoute(
              path: Routes.cloudSubfolderPattern,
              builder: (_, state) => CloudFolderPage(
                id: int.tryParse(state.pathParameters['id']!),
                path: state.uri.queryParameters['path'] ?? '',
              ),
            ),
          ],
        ),
        GoRoute(
          path: Routes.reconnectFolderPattern,
          // A link naming no folder shows the folders, rather than reconnecting none.
          pageBuilder: _rising(
            (_, state) => switch (int.tryParse(state.pathParameters['id']!)) {
              final id? => AddFolderPage(reconnect: id),
              null => const CloudFoldersPage(),
            },
          ),
        ),
      ],
    ),
    GoRoute(
      path: Routes.health,
      builder: (_, _) => const HealthPage(),
      routes: [
        GoRoute(path: Routes.healthChecksPattern, builder: (_, _) => const ChecksPage()),
        // Before the group's pattern, which would take its name.
        GoRoute(
          path: Routes.gonePattern,
          builder: (_, state) => GonePage(folderId: int.tryParse(state.uri.queryParameters['folder'] ?? '')),
        ),
        GoRoute(
          path: Routes.healthGroupPattern,
          // A group this build doesn't know (an old link) shows Library health.
          builder: (_, state) => switch (ProblemGroup.values.asNameMap()[state.pathParameters['group']]) {
            final group? => ProblemGroupPage(group: group),
            null => const HealthPage(),
          },
        ),
      ],
    ),
    GoRoute(
      path: Routes.settings,
      builder: (_, _) => const SettingsPage(),
      routes: [
        GoRoute(path: Routes.settingsBackupPattern, builder: (_, _) => const BackupPage()),
        GoRoute(path: Routes.settingsDataPattern, builder: (_, _) => const DataBatteryPage()),
        GoRoute(path: Routes.settingsDevicesPattern, builder: (_, _) => const DevicesPage()),
        GoRoute(path: Routes.settingsStoragePattern, builder: (_, _) => const StoragePage()),
        GoRoute(
          path: Routes.settingsGoogleClientPattern,
          builder: (_, state) => GoogleClientPage(signingIn: state.extra == true),
        ),
        GoRoute(path: Routes.settingsAboutPattern, builder: (_, _) => const AboutPage()),
        GoRoute(
          path: Routes.settingsSmartFeaturesPattern,
          builder: (_, _) => const SmartFeaturesPage(),
          routes: [
            GoRoute(
              path: Routes.smartFeaturePattern,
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
        GoRoute(path: Routes.hidePeoplePattern, pageBuilder: _rising((_, _) => const HidePeoplePage())),
        GoRoute(path: Routes.allPeoplePattern, builder: (_, _) => const PeoplePage(all: true)),
        GoRoute(path: Routes.mergePattern, pageBuilder: _rising((_, _) => const MergePage())),
        GoRoute(path: Routes.reviewPattern, pageBuilder: _rising((_, _) => const ReviewPage())),
      ],
    ),
    // Not under People: a person opens from Library, Search and the viewer too, and back
    // returns there.
    GoRoute(
      path: Routes.personPattern,
      // Keyed by the person, so moving to a group's new ID builds the page afresh.
      builder: (_, state) => PersonPage(key: ValueKey(state.pathParameters['id']), id: state.pathParameters['id']!),
      routes: [
        GoRoute(
          path: Routes.mergePattern,
          pageBuilder: _rising((_, state) => MergePage(into: state.pathParameters['id'])),
        ),
        GoRoute(
          path: Routes.reviewPattern,
          pageBuilder: _rising((_, state) => ReviewPage(id: state.pathParameters['id']!)),
        ),
        GoRoute(
          path: Routes.personCoverPattern,
          pageBuilder: _rising((_, state) => CoverPage(id: state.pathParameters['id']!)),
        ),
      ],
    ),
    // Over the shell, so the viewer is full screen; it fades in over the grid.
    GoRoute(
      path: Routes.viewerPattern,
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
