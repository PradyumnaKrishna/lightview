// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: the user's choices. Regenerate: dart run pigeon --input pigeons/choices.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/choices.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/choices/Choices.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.choices'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum MarkMessage { favorite, archived, hidden }

enum AlbumOutcome { done, notFound, invalidName, notReady }

/// [changed]: items whose mark moved (empty for albums); [notReady]: items without details, left unchanged.
class ItemsChangeMessage {
  ItemsChangeMessage({required this.outcome, required this.changed, required this.notReady});

  AlbumOutcome outcome;
  List<String> changed;
  List<String> notReady;
}

class CreatedAlbumMessage {
  CreatedAlbumMessage({required this.outcome});

  AlbumOutcome outcome;
  String? albumId;
}

@HostApi()
abstract class ChoicesApi {
  @async
  ItemsChangeMessage setMark(List<String> itemIds, MarkMessage mark, bool on);

  @async
  CreatedAlbumMessage createAlbum(String name);

  @async
  AlbumOutcome renameAlbum(String albumId, String name);

  @async
  AlbumOutcome deleteAlbum(String albumId);

  @async
  ItemsChangeMessage addToAlbum(String albumId, List<String> itemIds);

  @async
  ItemsChangeMessage removeFromAlbum(String albumId, List<String> itemIds);

  /// [itemId] null goes back to the album's newest item.
  @async
  AlbumOutcome setAlbumCover(String albumId, String? itemId);
}
