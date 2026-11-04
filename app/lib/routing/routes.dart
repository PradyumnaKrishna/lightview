// SPDX-License-Identifier: GPL-3.0-or-later

import '../domain/models/scope.dart';

/// Every path in the app, so links are written once.
abstract final class Routes {
  static const photos = '/photos';
  static const library = '/library';

  static const favorites = '/favorites';
  static const archive = '/archive';
  static const hidden = '/hidden';
  static const albums = '/albums';
  static const albumPath = '/albums/:id';
  static String album(String id) => '/albums/${Uri.encodeComponent(id)}';

  /// A folder of the library, by its path below the library folder ("" for it).
  static const folders = '/folders';
  static String folder(String path) => path.isEmpty ? folders : '$folders?path=${Uri.encodeComponent(path)}';

  /// The viewer over the whole timeline, on item `id`; `at` is where the timeline had it.
  static const viewer = '/view/:id';
  static String viewerOf(String id, int at, Scope scope) =>
      '/view/${Uri.encodeComponent(id)}?at=$at&scope=${Uri.encodeComponent(encodeScope(scope))}';

  /// Debug builds only.
  static const kit = '/kit';
}
