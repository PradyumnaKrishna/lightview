// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/export.dart';
import '../../domain/models/item_details.dart';
import '../../domain/models/opened.dart';
import '../../ui/format.dart';

/// The viewer's wording shared by several places, and text computed from values.
abstract final class ViewerStrings {
  static const play = 'Play';
  static const cantPlay = 'This video can\'t be played right now. Check the connection and try again.';

  /// Why an item or its original isn't shown.
  static String notOpened(NotOpenedReason reason) => switch (reason) {
    NotOpenedReason.waitingForWifi =>
      'Mobile data is set to download nothing. Connect to Wi-Fi, or change it in Settings › Library.',
    NotOpenedReason.undecodable => 'This phone can\'t display this file.',
    NotOpenedReason.noAccess => 'Light View can\'t read Drive. Sign in again in Library › Cloud.',
    NotOpenedReason.unavailable => 'Can\'t reach Drive right now.',
    NotOpenedReason.gone => 'This file is no longer in the library.',
    NotOpenedReason.stopped => 'Download stopped.',
  };

  /// The original pill while it downloads: "Original · 1.2 MB of 6.2 MB".
  static String originalProgress(ReadProgress? progress) => switch (progress) {
    null => 'Preparing original…',
    (:final bytes, total: final total?) => 'Original · ${formatBytes(bytes)} of ${formatBytes(total)}',
    (:final bytes, total: null) => 'Original · ${formatBytes(bytes)}',
  };

  /// "4000 × 3000".
  static String dimensions(int width, int height) => '$width × $height';

  /// "1:05".
  static String length(Duration d) => '${d.inMinutes}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';

  /// "09:14".
  static String time(DateTime at) => '${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';

  /// "UTC+05:30".
  static String utcOffset(Duration offset) {
    final minutes = offset.inMinutes.abs();
    final sign = offset.isNegative ? '-' : '+';
    return 'UTC$sign${(minutes ~/ 60).toString().padLeft(2, '0')}:${(minutes % 60).toString().padLeft(2, '0')}';
  }

  /// "f/1.8 · 1/120 s · ISO 50 · 26 mm", from what is known; empty when nothing is.
  static String exposure(ItemDetails d) => [
    if (d.fNumber case final f?) 'f/${f.toStringAsFixed(1)}',
    if (d.exposureTime case final t?) '$t s',
    if (d.iso case final iso?) 'ISO $iso',
    if (d.focalLength case final mm?) '${mm.toStringAsFixed(mm % 1 == 0 ? 0 : 1)} mm',
  ].join(' · ');

  /// "Panaji, Goa, India".
  static String place(Place p) => [p.city, p.region, p.country].whereType<String>().join(', ');
}
