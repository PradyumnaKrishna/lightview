// SPDX-License-Identifier: GPL-3.0-or-later
// Routes is a namespace of paths and path builders, read as `Routes.settings`, like
// Flutter's `Icons`: one set, written once.
// ignore_for_file: avoid_classes_with_only_static_members

import '../domain/models/health.dart';
import '../domain/models/scope.dart';
import '../domain/models/smart_features.dart';

/// `…Pattern` is relative to its parent route when nested.
abstract final class Routes {
  static const photos = '/photos';
  static const library = '/library';

  static const search = '/search';
  static const activity = '/activity';
  static const cloudFolders = '/cloud-folders';
  static const addFolderPattern = 'add';
  static String addFolder([String? account]) =>
      Uri(path: '$cloudFolders/$addFolderPattern', queryParameters: {'account': ?account}).toString();

  static const firstRun = '/first-run';

  static const phonePhotos = '/phone-photos';

  static String cloudFolder(int id) => '$cloudFolders/folder/$id';
  static const cloudFolderPattern = 'folder/:id';

  static String cloudSubfolder(int id, String path) =>
      Uri(path: '${cloudFolder(id)}/$cloudSubfolderPattern', queryParameters: {'path': path}).toString();
  static const cloudSubfolderPattern = 'sub';

  static String reconnectFolder(int id) => '$cloudFolders/reconnect/$id';
  static const reconnectFolderPattern = 'reconnect/:id';

  static const health = '/health';
  static const healthChecksPattern = 'checks';
  static const healthChecks = '$health/$healthChecksPattern';
  static String healthGroup(ProblemGroup group) => '$health/${group.name}';
  static const healthGroupPattern = ':group';

  static String gone({int? folderId}) =>
      Uri(path: '$health/$gonePattern', queryParameters: {'folder': ?folderId?.toString()}).toString();
  static const gonePattern = 'gone';

  static const settings = '/settings';
  static const settingsBackupPattern = 'backup';
  static const settingsBackup = '$settings/$settingsBackupPattern';
  static const settingsDataPattern = 'data';
  static const settingsData = '$settings/$settingsDataPattern';
  static const settingsDevicesPattern = 'devices';
  static const settingsDevices = '$settings/$settingsDevicesPattern';
  static const settingsStoragePattern = 'storage';
  static const settingsStorage = '$settings/$settingsStoragePattern';
  static const settingsGoogleClientPattern = 'google-client';
  static const settingsGoogleClient = '$settings/$settingsGoogleClientPattern';
  static const settingsAboutPattern = 'about';
  static const settingsAbout = '$settings/$settingsAboutPattern';
  static const settingsSmartFeaturesPattern = 'smart-features';
  static const settingsSmartFeatures = '$settings/$settingsSmartFeaturesPattern';
  static String smartFeature(Feature feature) => '$settingsSmartFeatures/${feature.name}';
  static const smartFeaturePattern = ':feature';

  /// A person's ID can be a group's, `group:…`, which changes when the user changes the group.
  static const people = '/people';
  static const hidePeoplePattern = 'hide';
  static const hidePeople = '$people/$hidePeoplePattern';

  static const allPeoplePattern = 'all';
  static const allPeople = '$people/$allPeoplePattern';

  /// Merged people go into the first picked; [mergeWith] into that person.
  static const mergePattern = 'merge';
  static const mergePeople = '$people/$mergePattern';
  static String person(String id) => '/person/${Uri.encodeComponent(id)}';
  static const personPattern = '/person/:id';
  static String mergeWith(String id) => '${person(id)}/$mergePattern';

  static const reviewPattern = 'review';
  static const reviewAll = '$people/$reviewPattern';
  static String reviewPerson(String id) => '${person(id)}/$reviewPattern';
  static const personCoverPattern = 'cover';
  static String personCover(String id) => '${person(id)}/$personCoverPattern';

  static const favorites = '/favorites';
  static const archive = '/archive';
  static const trash = '/trash';
  static const hidden = '/hidden';

  /// `at` is where that list had item `id`.
  static String viewerOf(String id, int at, Scope scope) =>
      '${viewerOfItem(id)}?at=$at&scope=${Uri.encodeComponent(encodeScope(scope))}';
  static const viewerPattern = '/view/:id';

  static String viewerOfItem(String id) => '/view/${Uri.encodeComponent(id)}';

  /// Debug builds only.
  static const kit = '/kit';
}
