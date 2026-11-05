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
    this.thumbnailPath,
  });

  final String id;
  final MediaKind kind;
  final DateTime capturedAt;
  final int width;
  final int height;

  final Duration? duration;
  final bool isFavorite;

  final String? thumbnailPath;

  @override
  bool operator ==(Object other) => other is MediaItem && other.id == id;

  @override
  int get hashCode => id.hashCode;
}
