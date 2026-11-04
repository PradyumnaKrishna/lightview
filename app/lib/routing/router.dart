// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:go_router/go_router.dart';

import '../presentation/pages/kit/kit_page.dart';
import '../presentation/pages/library_page.dart';
import '../presentation/pages/photos_page.dart';
import '../presentation/shell/home_shell.dart';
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
    if (kDebugMode) GoRoute(path: Routes.kit, builder: (_, _) => const KitPage()),
  ],
);
