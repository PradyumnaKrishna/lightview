// SPDX-License-Identifier: GPL-3.0-or-later
//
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
enum ScopeKind { timeline, favorites, archived, hidden, album, folder, search, person }

/// [path] below the library folder; "" for the library folder itself.
class FolderKeyMessage {
  FolderKeyMessage({required this.sourceId, required this.path});

  int sourceId;
  String path;
}

enum MediaTypeMessage { photos, videos, motionPhotos, livePhotos, raw, screenshots, panoramas }

/// [personId] still finds a person by an ID they moved from.
class ScopeMessage {
  ScopeMessage({required this.kind});

  ScopeKind kind;
  String? albumId;
  String? personId;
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

  /// Every one of these people is in the item, not any.
  List<String>? people;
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

class SummaryMessage {
  SummaryMessage({required this.count, required this.videos, required this.bytes, required this.favorites});

  int count;
  int videos;
  int bytes;
  int favorites;
  int? firstDay;
  int? lastDay;
}

/// Why Photo search can't take words now; the library's own search stands instead.
enum PhotoSearchUnavailableMessage { off, needsDownload, downloading, cantLoad }

/// Results when [unavailable] is null: [items] are item IDs in rank order, a snapshot indexing doesn't
/// change, and [indexingLeft] photos have no vector yet.
class PhotoSearchMessage {
  PhotoSearchMessage({required this.items, required this.indexingLeft});

  PhotoSearchUnavailableMessage? unavailable;
  List<String> items;
  int indexingLeft;
}

@HostApi()
abstract class LibraryApi {
  @async
  List<DayMessage> days(ScopeMessage scope);

  /// Whole days, covering at least the [items] newest items.
  @async
  List<DayMessage> newestDays(int items);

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

  @async
  SummaryMessage summary(List<String> ids);

  /// Words match names, and what is in a photo once Photo search is ready.
  @async
  PhotoSearchMessage photoSearch(SearchMessage search);

  /// In [ids]' order, leaving out items hidden or gone since.
  @async
  List<ItemMessage> itemsOf(List<String> ids);

  /// Opens the text tower ahead of a search when Photo search is ready; nothing otherwise.
  void prepareSearch();
}
