// SPDX-License-Identifier: GPL-3.0-or-later
//
// Contract v2: opening items in the viewer. Regenerate: dart run pigeon --input pigeons/viewer.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/viewer.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/viewer/Viewer.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.viewer'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// Why an item can't be shown now.
enum NotOpenedReason { waitingForWifi, undecodable, noAccess, unavailable, gone }

/// What opening an item gave.
sealed class OpenedMessage {}

/// A photo's preview file, at its displayed size.
class OpenedPhotoMessage extends OpenedMessage {
  OpenedPhotoMessage({required this.path, required this.width, required this.height});

  String path;
  int width;
  int height;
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

/// What saving or sharing did: [done] items, [notDone] that couldn't be read now (offline,
/// waiting for Wi-Fi, gone, or, for previews, none kept yet).
class CountMessage {
  CountMessage({required this.done, required this.notDone});
  int done;
  int notDone;
}

@HostApi()
abstract class ViewerApi {
  /// The photo's original at screen size (HD), downloading it as the user's read.
  @async
  OpenedMessage viewOriginal(String itemId);

  /// Saves the originals to Downloads/Light View, as the user's reads.
  @async
  CountMessage save(List<String> itemIds);

  /// Opens the share sheet with the items' previews already on the phone, or with
  /// [originals] their originals, downloaded first.
  @async
  CountMessage share(List<String> itemIds, bool originals);

  /// Opens [itemId]: downloads its preview when none is kept, as the user's read.
  @async
  OpenedMessage open(String itemId);
}
