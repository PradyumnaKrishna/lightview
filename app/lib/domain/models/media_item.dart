// SPDX-License-Identifier: GPL-3.0-or-later

enum MediaKind { photo, video }

/// [capturedAt] is the wall-clock time where it was taken, with no time zone: a photo
/// taken at 9 am shows 9 am wherever it is viewed.
class MediaItem {
  const MediaItem({
    required this.id,
    required this.kind,
    required this.capturedAt,
    required this.width,
    required this.height,
    this.duration,
    this.isFavorite = false,
    this.isMotionPhoto = false,
    this.isLivePhoto = false,
    this.isMarkable = true,
    this.thumbnailPath,
  });

  final String id;
  final MediaKind kind;
  final DateTime capturedAt;
  final int width;
  final int height;

  final Duration? duration;
  final bool isFavorite;

  /// A Google motion photo: its clip is inside the file.
  final bool isMotionPhoto;

  /// A Live Photo's still whose video is in the library, so the pair can play.
  final bool isLivePhoto;

  /// Its details are read, so it can be marked or added to albums; until then the
  /// engine has nothing to key the choice by.
  final bool isMarkable;

  final String? thumbnailPath;

  // Every field: providers notify only when a new value is unequal, so an item favorited
  // or given a thumbnail must not equal what it was.
  @override
  bool operator ==(Object other) =>
      other is MediaItem &&
      other.id == id &&
      other.kind == kind &&
      other.capturedAt == capturedAt &&
      other.width == width &&
      other.height == height &&
      other.duration == duration &&
      other.isFavorite == isFavorite &&
      other.isMotionPhoto == isMotionPhoto &&
      other.isLivePhoto == isLivePhoto &&
      other.isMarkable == isMarkable &&
      other.thumbnailPath == thumbnailPath;

  @override
  int get hashCode => Object.hash(
    id,
    kind,
    capturedAt,
    width,
    height,
    duration,
    isFavorite,
    isMotionPhoto,
    isLivePhoto,
    isMarkable,
    thumbnailPath,
  );
}
