// SPDX-License-Identifier: GPL-3.0-or-later

/// What opening an item in the viewer gave.
sealed class Opened {
  const Opened();
}

/// [motionUri] is null for a still, or offline with mobile data set to Never. [originalBytes] is
/// 0 when this is the original.
final class OpenedPhoto extends Opened {
  const OpenedPhoto({
    required this.path,
    required this.width,
    required this.height,
    this.motionUri,
    this.originalBytes = 0,
  });
  final String path;
  final int width;
  final int height;
  final String? motionUri;
  final int originalBytes;
}

/// A video, played from [uri]; [posterPath] is its frame once one is kept.
final class OpenedVideo extends Opened {
  const OpenedVideo({required this.uri, this.posterPath});
  final String uri;
  final String? posterPath;
}

enum NotOpenedReason { waitingForWifi, undecodable, noAccess, unavailable, gone, stopped }

final class NotOpened extends Opened {
  const NotOpened(this.reason);
  final NotOpenedReason reason;
}

/// Opening it with a fetch downloads the preview.
final class NotKept extends Opened {
  const NotKept();
}
