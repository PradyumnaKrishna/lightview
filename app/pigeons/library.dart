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
    required this.onPhone,
    required this.archived,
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

  /// Read where it is on the phone: its tile is Android's own thumbnail ([LibraryApi.phoneThumbnail]).
  bool onPhone;
  bool archived;

  /// In Android's trash until then, when Android deletes it.
  int? trashedUntil;
}

/// In the engine's order: the host maps a move by its position.
enum TrashMoveMessage { toTrash, restore, delete }

class SummaryMessage {
  SummaryMessage({
    required this.count,
    required this.bytes,
    required this.favorites,
    required this.onPhone,
    required this.archived,
    required this.trashed,
  });

  int count;
  int bytes;
  int favorites;

  /// The phone's own: they go to the Trash, where the others are archived.
  int onPhone;
  int archived;

  /// In Android's trash: they can only be restored or deleted.
  int trashed;
}

@HostApi()
abstract class LibraryApi {
  @async
  List<DayMessage> days(ItemQueryMessage query);

  /// Moves the phone's own among [itemIds] to Android's trash, back, or from there deletes them for good, after
  /// Android's dialog; others are left. Returns how many moved, 0 when the user said no.
  @async
  int moveToTrash(List<String> itemIds, TrashMoveMessage move);

  /// The phone's items in Android's trash, the next to be deleted first.
  @async
  List<ItemMessage> trashed();

  /// The file of a photo in Android's trash; null when it is gone.
  @async
  Uint8List? trashedPhoto(String itemId);

  /// Android's thumbnail of a phone item, JPEG at about [side] pixels; null when it has none.
  @async
  Uint8List? phoneThumbnail(String itemId, int side);

  /// Whole days, covering at least the [items] newest items.
  @async
  List<DayMessage> newestDays(int items);

  @async
  List<ItemMessage> between(ItemQueryMessage query, int fromDay, int untilDay);

  @async
  SummaryMessage summary(List<String> ids);

  /// In [ids]' order, leaving out items hidden or gone since, and unless asked for those [archived] or [trashed].
  @async
  List<ItemMessage> itemsOf(List<String> ids, bool archived, bool trashed);
}
