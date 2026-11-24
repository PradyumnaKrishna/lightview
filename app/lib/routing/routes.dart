// SPDX-License-Identifier: GPL-3.0-or-later
// Routes is a namespace of paths and path builders, read as `Routes.settings`, like
// Flutter's `Icons`: one set, written once.
// ignore_for_file: avoid_classes_with_only_static_members

import '../domain/models/health.dart';
import '../domain/models/scope.dart';
import '../domain/models/smart_features.dart';

/// Every path in the app, so links are written once.
abstract final class Routes {
  static const photos = '/photos';
  static const library = '/library';

  static const search = '/search';
  static const activity = '/activity';
  static const cloudFolders = '/cloud-folders';
  static const addFolder = '/cloud-folders/add';

  static const firstRun = '/first-run';

  /// Library folder [id]'s page: its subfolders, This folder, its own photos.
  static String cloudFolder(int id) => '/cloud-folders/folder/$id';

  static String cloudSubfolder(int id, String path) =>
      Uri(path: '/cloud-folders/folder/$id/sub', queryParameters: {'path': path}).toString();

  /// Reconnecting library folder [id], named [name], to its place in Drive.
  static String reconnectFolder(int id, String name) =>
      Uri(path: '/cloud-folders/reconnect/$id', queryParameters: {'name': name}).toString();
  static const health = '/health';
  static const healthChecks = '/health/checks';
  static String healthGroup(ProblemGroup group) => '/health/${group.name}';

  /// The files gone from Drive, in library folder [folderId] or in all.
  static String gone({int? folderId}) =>
      Uri(path: '/health/gone', queryParameters: {'folder': ?folderId?.toString()}).toString();
  static const settings = '/settings';
  static const settingsBackup = '/settings/backup';
  static const settingsData = '/settings/data';
  static const settingsDevices = '/settings/devices';
  static const settingsStorage = '/settings/storage';
  static const settingsAbout = '/settings/about';
  static const settingsSmartFeatures = '/settings/smart-features';
  static String smartFeature(Feature feature) => '/settings/smart-features/${feature.name}';

  /// A person's ID can be a group's, `group:…`, which changes when the user changes the group.
  static const people = '/people';
  static const hidePeople = '/people/hide';

  /// Every group nobody named, from 2 photos: People's Show all.
  static const allPeople = '/people/all';
  static const whosWho = '/people/whos-who';

  /// Picking people to merge, from People: they go into the first picked.
  static const mergePeople = '/people/merge';
  static String person(String id) => '/person/${Uri.encodeComponent(id)}';
  static String mergeWith(String id) => '${person(id)}/merge';
  static String reviewPerson(String id) => '${person(id)}/review';
  static String splitPerson(String id) => '${person(id)}/split';
  static String personCover(String id) => '${person(id)}/cover';

  /// The boxes on the faces in item [itemId], to correct who they are.
  static String editFaces(String itemId) => '/faces/${Uri.encodeComponent(itemId)}';
  static const favorites = '/favorites';
  static const archive = '/archive';
  static const hidden = '/hidden';
  static const albums = '/albums';
  static const albumPath = '/albums/:id';
  static String album(String id) => '/albums/${Uri.encodeComponent(id)}';

  /// The viewer over `scope`'s list, on item `id`; `at` is where that list had it.
  static const viewer = '/view/:id';
  static String viewerOf(String id, int at, Scope scope) =>
      '/view/${Uri.encodeComponent(id)}?at=$at&scope=${Uri.encodeComponent(encodeScope(scope))}';

  static String viewerOfItem(String id) => '/view/${Uri.encodeComponent(id)}';

  /// Debug builds only.
  static const kit = '/kit';
}
