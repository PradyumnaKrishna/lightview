// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: browsing the library. Every grid pages by day.
// Regenerate: dart run pigeon --input pigeons/library.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/library.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/library/Library.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.library'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum ScopeKind { timeline, favorites, archived, hidden, album, folder, search }

/// [path] below the library folder; "" for the library folder itself.
class FolderKeyMessage {
  FolderKeyMessage({required this.sourceId, required this.path});

  int sourceId;
  String path;
}

enum MediaTypeMessage { photos, videos, motionPhotos, livePhotos, raw, screenshots, panoramas }

/// What a grid shows: [albumId] for an album, [folder] for a folder, [search] for a search.
class ScopeMessage {
  ScopeMessage({required this.kind});

  ScopeKind kind;
  String? albumId;
  FolderKeyMessage? folder;
  SearchMessage? search;
}

/// Days are wall-clock dates as epoch days; [untilDay] is excluded.
class SearchMessage {
  SearchMessage({required this.words, required this.types});

  String words;
  String? place;
  String? camera;
  int? fromDay;
  int? untilDay;

  List<MediaTypeMessage> types;
}

/// [signature] moves when any of its tiles changes.
class DayMessage {
  DayMessage({required this.epochDay, required this.count, required this.signature});

  int epochDay;
  int count;
  int signature;
}

/// [capturedAt] is wall-clock time as epoch millis of its UTC fields.
class ItemMessage {
  ItemMessage({
    required this.id,
    required this.isVideo,
    required this.capturedAt,
    required this.width,
    required this.height,
    required this.isFavorite,
    required this.markable,
    required this.isMotionPhoto,
    required this.isLivePhoto,
  });

  String id;
  bool isVideo;
  int capturedAt;
  int width;
  int height;
  int? durationMs;

  /// A motion photo, or a Live Photo's still whose video is in the library.
  bool isMotionPhoto;
  bool isLivePhoto;
  bool isFavorite;
  bool markable;
  String? thumbnailPath;
}

class AlbumMessage {
  AlbumMessage({required this.id, required this.name, required this.count});

  String id;
  String name;
  int count;
  String? coverId;
}

class FacetMessage {
  FacetMessage({required this.name, required this.count});

  String name;
  int count;
}

/// A folder inside another: [folder] opens it; [items] are its own, not its subfolders'.
class FolderMessage {
  FolderMessage({required this.folder, required this.name, required this.items});

  FolderKeyMessage folder;
  String name;
  int items;
}

class SummaryMessage {
  SummaryMessage({required this.count, required this.videos, required this.bytes, required this.favorites});

  int count;
  int videos;
  int bytes;
  int favorites;
  int? firstDay;
  int? lastDay;
}

@HostApi()
abstract class LibraryApi {
  @async
  List<DayMessage> days(ScopeMessage scope);

  @async
  List<ItemMessage> between(ScopeMessage scope, int fromDay, int untilDay);

  @async
  List<AlbumMessage> albums();

  @async
  List<FacetMessage> places();

  @async
  List<FacetMessage> cameras();

  @async
  List<int> years();

  /// The folders inside [folder]; with none, the library folders themselves.
  @async
  List<FolderMessage> folders(FolderKeyMessage? folder);

  @async
  SummaryMessage summary(List<String> ids);
}
