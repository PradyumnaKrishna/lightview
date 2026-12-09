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
/// What a grid shows: the library's own scopes. A search by date is read through `SearchApi`.
sealed class ItemQueryMessage {}

class TimelineQueryMessage extends ItemQueryMessage {}

class FavoritesQueryMessage extends ItemQueryMessage {}

class ArchivedQueryMessage extends ItemQueryMessage {}

class HiddenQueryMessage extends ItemQueryMessage {}

class AlbumQueryMessage extends ItemQueryMessage {
  AlbumQueryMessage({required this.id});
  String id;
}

/// [path] below the library folder; "" for the library folder itself.
class FolderQueryMessage extends ItemQueryMessage {
  FolderQueryMessage({required this.sourceId, required this.path});
  int sourceId;
  String path;
}

/// [id] still finds a person by an ID they moved from.
class PersonQueryMessage extends ItemQueryMessage {
  PersonQueryMessage({required this.id});
  String id;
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
  List<DayMessage> days(ItemQueryMessage query);

  /// Whole days, covering at least the [items] newest items.
  @async
  List<DayMessage> newestDays(int items);

  @async
  List<ItemMessage> between(ItemQueryMessage query, int fromDay, int untilDay);

  @async
  List<AlbumMessage> albums();

  @async
  SummaryMessage summary(List<String> ids);

  /// In [ids]' order, leaving out items hidden or gone since.
  @async
  List<ItemMessage> itemsOf(List<String> ids);
}
