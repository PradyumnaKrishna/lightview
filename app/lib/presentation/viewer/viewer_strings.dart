// SPDX-License-Identifier: GPL-3.0-or-later

/// The viewer's wording.
abstract final class ViewerStrings {
  static const back = 'Back';
  static const favorite = 'Favorite';
  static const more = 'More';
  static const repair = 'Repair…';
  static const share = 'Share';
  static const hide = 'Hide';
  static const archive = 'Archive';
  static const hd = 'HD';
  static const details = 'Details';
  static const taken = 'Taken';
  static const size = 'Size';
  static const duration = 'Duration';
  static const loading = 'Loading';

  /// "4000 × 3000".
  static String dimensions(int width, int height) => '$width × $height';

  /// "1:05".
  static String length(Duration d) => '${d.inMinutes}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';

  /// "09:14".
  static String time(DateTime at) => '${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';
}
