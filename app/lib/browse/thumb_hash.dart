// SPDX-License-Identifier: GPL-3.0-or-later
//
// Decoder ported from ThumbHash by Evan Wallace (https://github.com/evanw/thumbhash,
// java/com/madebyevan/thumbhash/ThumbHash.java), used under the MIT licence:
//
//   Copyright (c) 2023 Evan Wallace
//
//   Permission is hereby granted, free of charge, to any person obtaining a copy of
//   this software and associated documentation files (the "Software"), to deal in the
//   Software without restriction, including without limitation the rights to use, copy,
//   modify, merge, publish, distribute, sublicense, and/or sell copies of the Software,
//   and to permit persons to whom the Software is furnished to do so, subject to the
//   following conditions: The above copyright notice and this permission notice shall
//   be included in all copies or substantial portions of the Software.
//
//   THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED.
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/painting.dart';

/// A ThumbHash placeholder rendered to a ~32 px image, painted (scaled up and blurred
/// by filtering) before a grid thumbnail loads.
@immutable
class ThumbHashImage extends ImageProvider<ThumbHashImage> {
  const ThumbHashImage(this.hash);

  final Uint8List hash;

  @override
  Future<ThumbHashImage> obtainKey(ImageConfiguration configuration) => SynchronousFuture(this);

  @override
  ImageStreamCompleter loadImage(ThumbHashImage key, ImageDecoderCallback decode) =>
      OneFrameImageStreamCompleter(_decode());

  Future<ImageInfo> _decode() async {
    final (width, height, rgba) = thumbHashToRgba(hash);
    final buffer = await ui.ImmutableBuffer.fromUint8List(rgba);
    final descriptor = ui.ImageDescriptor.raw(
      buffer,
      width: width,
      height: height,
      pixelFormat: ui.PixelFormat.rgba8888,
    );
    final codec = await descriptor.instantiateCodec();
    final frame = await codec.getNextFrame();
    descriptor.dispose();
    buffer.dispose();
    return ImageInfo(image: frame.image);
  }

  @override
  bool operator ==(Object other) => other is ThumbHashImage && listEquals(other.hash, hash);

  @override
  int get hashCode => Object.hashAll(hash);
}

/// Decodes a ThumbHash to non-premultiplied RGBA pixels: (width, height, pixels).
(int, int, Uint8List) thumbHashToRgba(Uint8List hash) {
  final header24 = hash[0] | (hash[1] << 8) | (hash[2] << 16);
  final header16 = hash[3] | (hash[4] << 8);
  final lDc = (header24 & 63) / 63.0;
  final pDc = ((header24 >> 6) & 63) / 31.5 - 1.0;
  final qDc = ((header24 >> 12) & 63) / 31.5 - 1.0;
  final lScale = ((header24 >> 18) & 31) / 31.0;
  final hasAlpha = (header24 >> 23) != 0;
  final pScale = ((header16 >> 3) & 63) / 63.0;
  final qScale = ((header16 >> 9) & 63) / 63.0;
  final isLandscape = (header16 >> 15) != 0;
  final lx = math.max(3, isLandscape ? (hasAlpha ? 5 : 7) : header16 & 7);
  final ly = math.max(3, isLandscape ? header16 & 7 : (hasAlpha ? 5 : 7));
  final aDc = hasAlpha ? (hash[5] & 15) / 15.0 : 1.0;
  final aScale = ((hash[5] >> 4) & 15) / 15.0;

  // Varying factors; saturation is boosted 1.25× to make up for quantisation.
  final acStart = hasAlpha ? 6 : 5;
  var acIndex = 0;
  List<double> channel(int nx, int ny, double scale) {
    final ac = <double>[];
    for (var cy = 0; cy < ny; cy++) {
      for (var cx = cy > 0 ? 0 : 1; cx * ny < nx * (ny - cy); cx++) {
        final data = hash[acStart + (acIndex >> 1)] >> ((acIndex & 1) << 2);
        ac.add(((data & 15) / 7.5 - 1.0) * scale);
        acIndex++;
      }
    }
    return ac;
  }

  final lAc = channel(lx, ly, lScale);
  final pAc = channel(3, 3, pScale * 1.25);
  final qAc = channel(3, 3, qScale * 1.25);
  final aAc = hasAlpha ? channel(5, 5, aScale) : const <double>[];

  final ratio = _aspectRatio(hash);
  final w = (ratio > 1 ? 32.0 : 32.0 * ratio).round();
  final h = (ratio > 1 ? 32.0 / ratio : 32.0).round();
  final rgba = Uint8List(w * h * 4);
  final cxStop = math.max(lx, hasAlpha ? 5 : 3);
  final cyStop = math.max(ly, hasAlpha ? 5 : 3);
  final fx = List<double>.filled(cxStop, 0);
  final fy = List<double>.filled(cyStop, 0);
  int byte(double v) => math.max(0, (255.0 * math.min(1.0, v)).round());

  for (var y = 0, i = 0; y < h; y++) {
    for (var x = 0; x < w; x++, i += 4) {
      var l = lDc, p = pDc, q = qDc, a = aDc;
      for (var cx = 0; cx < cxStop; cx++) {
        fx[cx] = math.cos(math.pi / w * (x + 0.5) * cx);
      }
      for (var cy = 0; cy < cyStop; cy++) {
        fy[cy] = math.cos(math.pi / h * (y + 0.5) * cy);
      }
      for (var cy = 0, j = 0; cy < ly; cy++) {
        final fy2 = fy[cy] * 2.0;
        for (var cx = cy > 0 ? 0 : 1; cx * ly < lx * (ly - cy); cx++, j++) {
          l += lAc[j] * fx[cx] * fy2;
        }
      }
      for (var cy = 0, j = 0; cy < 3; cy++) {
        final fy2 = fy[cy] * 2.0;
        for (var cx = cy > 0 ? 0 : 1; cx < 3 - cy; cx++, j++) {
          final f = fx[cx] * fy2;
          p += pAc[j] * f;
          q += qAc[j] * f;
        }
      }
      if (hasAlpha) {
        for (var cy = 0, j = 0; cy < 5; cy++) {
          final fy2 = fy[cy] * 2.0;
          for (var cx = cy > 0 ? 0 : 1; cx < 5 - cy; cx++, j++) {
            a += aAc[j] * fx[cx] * fy2;
          }
        }
      }
      final b = l - 2.0 / 3.0 * p;
      final r = (3.0 * l - b + q) / 2.0;
      final g = r - q;
      rgba[i] = byte(r);
      rgba[i + 1] = byte(g);
      rgba[i + 2] = byte(b);
      rgba[i + 3] = byte(a);
    }
  }
  return (w, h, rgba);
}

double _aspectRatio(Uint8List hash) {
  final header = hash[3];
  final hasAlpha = (hash[2] & 0x80) != 0;
  final isLandscape = (hash[4] & 0x80) != 0;
  final lx = isLandscape ? (hasAlpha ? 5 : 7) : header & 7;
  final ly = isLandscape ? header & 7 : (hasAlpha ? 5 : 7);
  return lx / ly;
}
