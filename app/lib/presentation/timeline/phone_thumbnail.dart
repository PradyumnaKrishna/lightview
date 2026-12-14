// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';

typedef PhoneThumbnailLoader = Future<Uint8List?> Function(String itemId, int side);

/// Android's own thumbnail of a phone item, from its cache: nothing of ours is written. Keyed by the item
/// and size alone, so a tile built again finds it decoded.
@immutable
class PhoneThumbnail extends ImageProvider<PhoneThumbnail> {
  const PhoneThumbnail(this.itemId, this.side, this._load);

  final String itemId;
  final int side;
  final PhoneThumbnailLoader _load;

  @override
  Future<PhoneThumbnail> obtainKey(ImageConfiguration configuration) => SynchronousFuture(this);

  @override
  ImageStreamCompleter loadImage(PhoneThumbnail key, ImageDecoderCallback decode) =>
      OneFrameImageStreamCompleter(_image(decode));

  Future<ImageInfo> _image(ImageDecoderCallback decode) async {
    final bytes = await _load(itemId, side);
    if (bytes == null) throw StateError('No thumbnail for $itemId');
    final codec = await decode(await ui.ImmutableBuffer.fromUint8List(bytes));
    return ImageInfo(image: (await codec.getNextFrame()).image);
  }

  @override
  bool operator ==(Object other) => other is PhoneThumbnail && other.itemId == itemId && other.side == side;

  @override
  int get hashCode => Object.hash(itemId, side);
}
