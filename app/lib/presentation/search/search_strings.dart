// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/search_query.dart';
import '../../ui/format.dart';

/// Search's wording.
abstract final class SearchStrings {
  static const open = 'Search';
  static const hint = 'Places, cameras, albums, file names';
  static const clearWords = 'Clear';
  static const place = 'Place';
  static const camera = 'Camera';
  static const date = 'Date';
  static const type = 'Type';
  static const apply = 'Apply';
  static const recent = 'Recently taken';
  static const videos = 'Videos';
  static const favorites = 'Favorites';
  static const lastMonth = 'Last month';
  static const last3Months = 'Last 3 months';
  static const last9Months = 'Last 9 months';
  static const pickRange = 'Pick a range';
  static const nothing = 'Nothing matches';
  static const nothingMessage = 'Words match file names, folders, cameras, places and album names.';
  static const noOptions = 'Nothing to choose yet';

  static String inYear(int year) => 'In $year';
  static String results(int n) => n == 1 ? '1 result' : '${formatCount(n)} results';

  static String typeName(SearchType type) => switch (type) {
    SearchType.photos => 'Photos',
    SearchType.videos => 'Videos',
    SearchType.motionPhotos => 'Motion photos',
    SearchType.livePhotos => 'Live Photos',
    SearchType.raw => 'RAW',
    SearchType.screenshots => 'Screenshots',
    SearchType.panoramas => 'Panoramas',
  };

  /// "Photos", or "Photos +2" for several.
  static String types(Set<SearchType> types) {
    final first = SearchType.values.firstWhere(types.contains);
    return types.length == 1 ? typeName(first) : '${typeName(first)} +${types.length - 1}';
  }

  /// "12 Mar – 3 Apr 2024", for a picked range; [until] is the day after its end.
  static String range(DateTime from, DateTime until) => formatDays(from, until.subtract(const Duration(days: 1)));

  /// "Still reading 1,204 photos' details: places and cameras may be missing".
  static String incomplete(int left) =>
      'Still reading ${formatCount(left)} photos\' details: places and cameras may be missing';
}
