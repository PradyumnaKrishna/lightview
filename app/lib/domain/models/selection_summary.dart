// SPDX-License-Identifier: GPL-3.0-or-later

class SelectionSummary {
  const SelectionSummary({
    required this.count,
    required this.photos,
    required this.videos,
    required this.bytes,
    this.favorites = 0,
    required this.days,
  });

  final int count;
  final int photos;
  final int videos;
  final int bytes;

  /// When all are, Favorite unfavorites.
  final int favorites;

  /// Wall-clock dates; null when the engine gave none.
  final ({DateTime first, DateTime last})? days;
}
