// SPDX-License-Identifier: GPL-3.0-or-later

/// What opening an item in the viewer gave.
sealed class Opened {
  const Opened();
}

/// A photo's preview file, [width] × [height] as shown.
final class OpenedPhoto extends Opened {
  const OpenedPhoto({required this.path, required this.width, required this.height});
  final String path;
  final int width;
  final int height;
}

/// A video, played from [uri]; [posterPath] is its frame once one is kept.
final class OpenedVideo extends Opened {
  const OpenedVideo({required this.uri, this.posterPath});
  final String uri;
  final String? posterPath;
}

/// Why an item can't be shown now: [noAccess] until the user signs in again, [gone]
/// once its file left Drive.
enum NotOpenedReason { waitingForWifi, undecodable, noAccess, unavailable, gone }

final class NotOpened extends Opened {
  const NotOpened(this.reason);
  final NotOpenedReason reason;
}
