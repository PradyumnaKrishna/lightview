// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/viewer.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/viewer.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/viewer/Viewer.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.viewer'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// [stopped]: the user stopped the download from its notification. [notKept]: opened without
/// fetching, and no preview is on the phone yet.
/// [tooLarge]: a video larger than this phone's hardware decodes. [phoneNoAccess]: the app may no longer read
/// the phone's photos.
enum NotOpenedReason {
  waitingForWifi,
  undecodable,
  noAccess,
  phoneNoAccess,
  unavailable,
  gone,
  stopped,
  notKept,
  tooLarge,
}

sealed class OpenedMessage {}

/// [originalBytes]: what viewing the original downloads (for a motion photo, only the still's). [path] is null for a
/// photo in Android's trash, which the library's `trashedPhoto` reads.
class OpenedPhotoMessage extends OpenedMessage {
  OpenedPhotoMessage({required this.width, required this.height, required this.originalBytes});

  String? path;
  int width;
  int height;
  String? motionUri;
  int originalBytes;
}

/// [posterPath] once its frame is kept.
class OpenedVideoMessage extends OpenedMessage {
  OpenedVideoMessage({required this.uri, this.posterPath});

  String uri;
  String? posterPath;
}

class NotOpenedMessage extends OpenedMessage {
  NotOpenedMessage({required this.reason});

  NotOpenedReason reason;
}

enum NotExportedMessage {
  hidden,
  gone,
  waitingForWifi,
  noPreview,
  offline,
  signedOut,
  noPermission,
  noSpace,
  unreadable,

  /// Saving: it is already on this phone.
  onPhone,
  unknown,
}

class ExportMessage {
  ExportMessage({required this.done, required this.notDone, required this.cancelled});

  int done;
  List<NotExportedMessage> notDone;
  bool cancelled;
}

/// [file] counts from 1.
class ExportProgressMessage {
  ExportProgressMessage({
    required this.saving,
    required this.file,
    required this.files,
    required this.bytes,
    required this.totalBytes,
  });

  bool saving;
  int file;
  int files;
  int bytes;
  int totalBytes;
}

enum UnreadableCauseMessage { headersTooLarge, unknownFormat, damaged }

/// [takenAt] is wall-clock time as epoch millis of its UTC fields; [width] and [height] as shown,
/// [rotated] when the orientation swapped them.
class ItemDetailsMessage {
  ItemDetailsMessage({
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
    required this.markable,
    required this.onPhone,
  });

  String name;

  /// The library folder it is in, as the folders' pages know it.
  int folderId;
  String folderPath;
  int sizeBytes;
  String? mimeType;
  bool isVideo;
  int takenAt;
  int? utcOffsetMinutes;
  bool dateFromFile;
  int? width;
  int? height;
  bool rotated;
  int? durationMs;
  String? camera;
  String? lens;
  double? fNumber;
  String? exposureTime;
  int? iso;
  double? focalLength;
  String? city;
  String? region;
  String? country;

  /// The catalog place it is named after, as a search names it.
  String? placeId;
  double? latitude;
  double? longitude;
  String? description;
  int? rating;
  bool isMotionPhoto;
  bool isLivePhoto;
  String? burstId;
  UnreadableCauseMessage? unreadable;
  bool isFavorite;
  bool isArchived;
  bool isHidden;
  bool markable;
  bool onPhone;
}

/// Box in thousandths of the upright photo; [atBack] for a small face nobody named.
class ItemFaceMessage {
  ItemFaceMessage({
    required this.key,
    required this.x0,
    required this.y0,
    required this.x1,
    required this.y1,
    required this.atBack,
  });

  String key;
  int x0;
  int y0;
  int x1;
  int y1;
  String? personId;
  String? name;
  bool atBack;
}

/// [details] null once it is gone; [faces] null while People is off.
class ViewerItemMessage {
  ViewerItemMessage({required this.opened});

  OpenedMessage opened;
  ItemDetailsMessage? details;
  List<ItemFaceMessage>? faces;
}

@HostApi()
abstract class ViewerApi {
  /// Counts as the user's read.
  @async
  OpenedMessage viewOriginal(String itemId);

  /// Counts as the user's reads; [cancelExport] stops it.
  @async
  ExportMessage save(List<String> itemIds);

  /// Shares previews already on the phone, or with [originals] the originals, downloaded first.
  @async
  ExportMessage share(List<String> itemIds, bool originals);

  void cancelExport();

  /// With [fetch], a missing preview is downloaded as the user's read; without, that is
  /// [NotOpenedReason.notKept].
  @async
  ViewerItemMessage open(String itemId, bool fetch);
}

@EventChannelApi()
abstract class ViewerEvents {
  /// A few times a second while bytes arrive.
  ExportProgressMessage exportProgress();
}
