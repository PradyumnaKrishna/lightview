// SPDX-License-Identifier: GPL-3.0-or-later
import 'media_item.dart';

/// Read from the phone alone (no download). Optional fields are null until known.
final class ItemDetails {
  const ItemDetails({
    required this.name,
    required this.folderId,
    required this.folderPath,
    required this.sizeBytes,
    required this.isVideo,
    required this.takenAt,
    required this.dateFromFile,
    required this.rotated,
    required this.isMotionPhoto,
    required this.isLivePhoto,
    required this.isFavorite,
    required this.isArchived,
    required this.isHidden,
    required this.isMarkable,
    this.onPhone = false,
    this.mimeType,
    this.utcOffset,
    this.width,
    this.height,
    this.duration,
    this.camera,
    this.lens,
    this.fNumber,
    this.exposureTime,
    this.iso,
    this.focalLength,
    this.place,
    this.placeId,
    this.latitude,
    this.longitude,
    this.description,
    this.rating,
    this.burstId,
    this.unreadable,
  });

  final String name;

  /// The library folder it is in.
  final int folderId;

  /// Its folder inside the library folder, "" at the top.
  final String folderPath;
  final int sizeBytes;
  final String? mimeType;
  final bool isVideo;

  /// Wall-clock time where it was taken, in UTC fields (as on tiles).
  final DateTime takenAt;

  /// null when the time zone is unknown.
  final Duration? utcOffset;

  /// The file had no date, so its modification time stands in.
  final bool dateFromFile;

  /// Width and height as shown; [rotated] when its orientation turned them a quarter.
  final int? width;
  final int? height;
  final bool rotated;
  final Duration? duration;

  final String? camera;
  final String? lens;
  final double? fNumber;

  final String? exposureTime;
  final int? iso;

  /// In millimetres.
  final double? focalLength;
  final Place? place;

  /// The catalog place it is named after, as a search names it.
  final String? placeId;
  final double? latitude;
  final double? longitude;
  final String? description;

  final int? rating;
  final bool isMotionPhoto;
  final bool isLivePhoto;
  final String? burstId;

  final UnreadableCause? unreadable;
  final bool isFavorite;
  final bool isArchived;
  final bool isHidden;

  final bool isMarkable;
  final bool onPhone;

  /// Its thumbnail is not known here, so the preview loads without one under it.
  MediaItem toMediaItem(String id) => MediaItem(
    id: id,
    kind: isVideo ? MediaKind.video : MediaKind.photo,
    capturedAt: takenAt,
    width: width ?? 0,
    height: height ?? 0,
    duration: duration,
    isFavorite: isFavorite,
    isMotionPhoto: isMotionPhoto,
    isLivePhoto: isLivePhoto,
    isMarkable: isMarkable,
    onPhone: onPhone,
  );
}

typedef Place = ({String city, String? region, String? country});

enum UnreadableCause { headersTooLarge, unknownFormat, damaged }
